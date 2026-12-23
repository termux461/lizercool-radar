package com.lizercool.radar;

import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.time.Instant;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

/** JVM harness using real Android JSON classes and an in-memory transport. No DNS or network. */
public final class RadarApiContractTest {
    static int assertions;
    static final String ORIGIN="https://fixture.example.test", TOKEN="a".repeat(64);
    static class Response extends HttpsURLConnection {
        final int code; byte[] data; String retry=null, type="application/json", encoding=null, verb;
        long advertised=-1; boolean closed; ByteArrayOutputStream sent=new ByteArrayOutputStream();
        Response(URL u,int code,String body){super(u);this.code=code;data=body.getBytes(StandardCharsets.UTF_8);}
        @Override public String getCipherSuite(){return "";}
        @Override public Certificate[] getLocalCertificates(){return null;}
        @Override public Certificate[] getServerCertificates(){return null;}
        @Override public int getResponseCode(){return code;}
        @Override public String getContentType(){return type;}
        @Override public String getContentEncoding(){return encoding;}
        @Override public long getContentLengthLong(){return advertised;}
        @Override public String getHeaderField(String name){return "Retry-After".equals(name)?retry:null;}
        @Override public InputStream getInputStream(){return new ByteArrayInputStream(data);}
        @Override public OutputStream getOutputStream(){return sent;}
        @Override public void disconnect(){closed=true;}
        @Override public boolean usingProxy(){return false;}
        @Override public void connect(){}
        @Override public void setRequestMethod(String method){this.verb=method;}
    }
    static class Fixture implements RadarApi.Factory {
        Response last; String path,body; Response planned; int code=200,opens=0;
        final RadarApi api;
        Fixture(String token){api=new RadarApi(ORIGIN,token,this);}
        Fixture next(int c,String b){code=c;body=b;return this;}
        @Override public HttpsURLConnection open(URL u) {
            opens++; path=u.toString(); last=planned==null?new Response(u,code,body):planned; planned=null; return last;
        }
        void request(String method,String route,boolean auth) {
            eq(ORIGIN+"/api/v1/nodes/"+route,path); eq(method,last.verb); eq(false,last.getInstanceFollowRedirects());
            eq(auth?("Bearer "+TOKEN):null,last.getRequestProperty("Authorization")); eq(true,last.closed); eq(false,last.getUseCaches());
        }
    }
    interface Throwing{void run() throws Exception;}
    static void fail(Throwing t) throws Exception{try{t.run();throw new AssertionError("Expected refusal");}catch(IOException | IllegalArgumentException ex){assertions++;}}
    static void eq(Object a,Object b){if(!Objects.equals(a,b))throw new AssertionError("Assertion "+assertions+" failed");assertions++;}
    static void invalidJson(Fixture f,String text) throws Exception {f.next(200,text);fail(f.api::tasks);}
    public static void main(String[]args)throws Exception{
        eq(ORIGIN,RadarApi.normalizeOrigin("HTTPS://FIXTURE.EXAMPLE.TEST:443/"));
        eq(ORIGIN+":8443",RadarApi.normalizeOrigin(ORIGIN+":8443/"));
        for(String x:new String[]{"",null,"http://a.test","https://u@a.test","https://a.test:0","https://a.test:65536","https://a.test:","https://a.test:0443","https://a.test/p","https://a.test?","https://a.test/#f","https://a.test\\evil","https://127.0.0.1","https://[::1]","https://a..test","https://a.test.","https://x%40a.test","https://a.test\r\n","https://bad_host.test"})
            fail(()->RadarApi.normalizeOrigin(x));
        fail(()->new RadarApi(ORIGIN,"bearer\r\ninvalid"));
        Fixture guest=new Fixture(null);
        guest.next(201,"{\"token\":\""+TOKEN+"\",\"approved\":false}");
        eq(TOKEN,guest.api.register("lri_"+"d".repeat(64),"Москва","Моя сеть","mobile").getString("token"));
        guest.request("POST","register",false);
        eq("Москва", new JSONObject(guest.last.sent.toString("UTF-8")).getString("region"));
        fail(guest.api::me); eq(1,guest.opens);
        fail(()->guest.api.register("x","test","tel\nsecret","mobile")); eq(1,guest.opens);
        Fixture f=new Fixture(TOKEN);
        fail(()->f.api.register("x","t","m","fixed")); eq(0,f.opens);
        f.next(200,"{\"approved\":false,\"blocked\":false,\"paused\":true,\"public_web_opt_in\":false,\"id\":1,\"region\":\"region\",\"operator\":\"ISP\",\"net_type\":\"fixed\"}");
        eq(1L,f.api.me().getLong("id"));f.request("GET","me",true);
        f.next(200,"{\"poll_seconds\":30,\"timeout_ms\":10000}");eq(30,f.api.config().getInt("poll_seconds"));f.request("GET","config",true);
        f.next(200,"{\"ok\":true}");f.api.heartbeat();f.request("POST","heartbeat",true);
        f.next(200,"{\"completed\":3}");eq(3,f.api.stats().getInt("completed"));f.request("GET","stats",true);
        f.next(200,"{\"tasks\":[]}");eq(0,f.api.tasks().getJSONArray("tasks").length());f.request("GET","tasks?capabilities=v4&public_web=1",true);
        f.next(204,"");f.api.patchMe(true,null);f.request("PATCH","me",true);eq("{\"paused\":true}",f.last.sent.toString("UTF-8"));
        f.next(204,"");f.api.patchMe(null,true);eq("{\"public_web_opt_in\":true}",f.last.sent.toString("UTF-8"));
        fail(()->f.api.patchMe(null,null));
        f.next(200,"{\"accepted\":true,\"duplicate\":true}");
        String exact="{ \"check_id\" : 1, \"ok\" : false, \"latency_ms\" : 9, \"lease_id\" : \"" + "d".repeat(64)+"\" }";
        f.api.postResult(exact);eq(exact,f.last.sent.toString("UTF-8"));f.request("POST","results",true);
        f.next(200,"{\"accepted\":false}");fail(()->f.api.postResult(exact));
        int opened=f.opens;
        for(String suffix:new String[]{"\"host\":\"private.example\"","\"headers\":{}","\"metrics\":{\"raw_response\":\"sensitive\"}","\"metrics\":{\"dns_ms\":30001}","\"metrics\":{\"http_status\":600}","\"metrics\":{\"tls_version\":\"1.1\"}","\"metrics\":{\"error_code\":\"unfiltered error!\"}","\"metrics\":{\"dns_ms\":1,\"dns_ms\":2}","\"metrics\":[]","\"ok\":true"}){
            String invalid=exact.substring(0,exact.lastIndexOf('}'))+","+suffix+"}";
            fail(()->f.api.postResult(invalid));eq(opened,f.opens);
        }
        String metered=exact.substring(0,exact.lastIndexOf('}'))+",\"metrics\":{\"dns_ms\":1,\"connect_ms\":2,\"tls_ms\":3,\"http_ms\":4,\"http_status\":451,\"error_code\":\"http_status\",\"tls_version\":\"1.3\",\"tls_days_left\":30}}";
        f.next(200,"{\"accepted\":true}");f.api.postResult(metered);eq(metered,f.last.sent.toString("UTF-8"));
        f.next(204,"");f.api.deleteMe();f.request("DELETE","me",true);
        f.next(200,"{\"token\":\""+TOKEN+"\"}");eq(TOKEN,f.api.refresh().getString("token"));f.request("POST","refresh",true);
        for(int code:new int[]{301,307,400,401,403,409,429,503}){
            int before=f.opens;Response c=new Response(new URL(ORIGIN),code,"do-not-log-this-secret");c.retry="15";f.planned=c;
            try{f.api.tasks();throw new AssertionError();}catch(RadarApi.ApiException e){eq(code,e.status);eq(15L,e.retryAfterSeconds);eq(false,e.getMessage().contains("secret"));}
            eq(before+1,f.opens);eq(true,c.closed);
        }
        for(String j:new String[]{"{}","{\"tasks\":{}}","{\"tasks\":[],\"tasks\":[]}","{\"tasks\":[{\"a\":{},\"\\u0061\":1}]}","{\"tasks\":[{\"check_id\":1.1}]}","{\"tasks\":[{\"check_id\":1e1}]}","{\"tasks\":[{\"n\":9999999999999999999999999}]}","{'tasks':[]}","{\"tasks\":[]}{}","{\"tasks\":[]} null","{\"tasks\":[1,2,3,4,5,6]}","{\"tasks\":["+"[".repeat(20)+"0"+"]".repeat(20)+"]}","{\"tasks\":[],\"unused\":\""+"a".repeat(65537)+"\"}"})invalidJson(f,j);
        for(int variant=0;variant<4;variant++){
            Response c=new Response(new URL(ORIGIN),200,"{\"tasks\":[]}");
            if(variant==0)c.data=new byte[]{(byte)0xc0,(byte)0x80};
            if(variant==1)c.encoding="gzip";if(variant==2)c.type="text/html";if(variant==3)c.advertised=100000L;
            f.planned=c;fail(f.api::tasks);
        }
        Instant when=Instant.parse("2026-01-01T00:00:00Z");
        eq(5L,RadarApi.retrySeconds("Thu, 1 Jan 2026 00:00:05 GMT",when));eq(86400L,RadarApi.retrySeconds("999999999",when));eq(-1L,RadarApi.retrySeconds("none",when));
        CookieHandler.setDefault(new CookieManager());
        try{int before=f.opens;fail(f.api::tasks);eq(before,f.opens);}finally{CookieHandler.setDefault(null);}
        int before=f.opens;f.api.cancel();fail(f.api::tasks);eq(before,f.opens);
        System.out.println("PASS RadarApiContractTest: "+assertions+" assertions; fixture transport only");
    }
}
