package com.lizercool.radar;

import org.junit.Test;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.junit.Assert.*;

public class PublicProbeTest {
    static final long NOW=1700000000000L;
    static JSONObject lease()throws Exception {
        return new JSONObject().put("check_id",12).put("catalog_target_id",849).put("lease_id",String.join("",Collections.nCopies(64,"a")))
            .put("lease_until",Instant.ofEpochMilli(NOW+120000).toString()).put("kind","https").put("port",443).put("public_web",true)
            .put("scope","public_web").put("host","authorized.example.org").put("metrics_version",1).put("public_ips",new JSONArray().put("8.8.8.8").put("2606:4700:4700::1111"));
    }
    @Test public void validTaskAndFixedMatrix()throws Exception{
        JSONObject o=lease();for(String k:new String[]{"dns","tls","http","https"}){int p=k.equals("dns")?53:k.equals("http")?80:443;
            assertEquals(k,PublicTask.parse(o.put("kind",k).put("port",p),NOW).kind);}
    }
    @Test public void strictSchemaAndLease()throws Exception{
        Object[][] mutations={{"public_web",false},{"scope","owner"},{"check_id","12"},{"metrics_version",true},{"catalog_target_id",0},
            {"check_id",1.2},{"check_id",-1},{"port",8443},{"kind","tcp"},{"lease_id","A"},{"lease_until",Instant.ofEpochMilli(NOW).toString()},
            {"lease_until",Instant.ofEpochMilli(NOW+300001).toString()},{"headers",new JSONObject()},{"path","/"},{"port","443"},
            {"public_ips",new JSONArray()},{"public_ips",new JSONArray().put("8.8.8.8").put("8.8.8.8")}};
        for(Object[] m:mutations){JSONObject j=lease().put((String)m[0],m[1]);
            assertThrows(m[0].toString(),IllegalArgumentException.class,()->PublicTask.parse(j,NOW));}
    }
    @Test public void hostileNamesAndIps(){
        for(String host:new String[]{"LOCALHOST","name.home.arpa","https://abc.org:443/","a-bad.local","localhost","x.example","a.123","a.0x7f","127.0.0.1","a..com","aa.com.","evil.org\r\nHost:y","*.host.net","x/a.net","x..xn--p1ai"})
            assertFalse(host,PublicTask.validHost(host));
        assertTrue(PublicTask.validHost("xn--e1afmkfd.xn--p1ai"));assertFalse(PublicTask.validHost("a-.org"));
        for(String s:new String[]{"192.0.2.1","127.1.2.3","169.254.169.254","100.64.0.0","168.63.129.16","198.18.0.1","::ffff:8.8.8.8","::ffff:0808:0808","64:ff9b::808:808","fe80::1%1","2001:db8::a","2002::1","2001:1::1","3fff:0fff::1","10.1.2.3","example.org","127.1","127.0.00.1"}) {
            InetAddress a=PublicTask.parseIp(s);assertTrue(s,a==null||!PublicTask.isPublic(a.getAddress()));}
    }
    @Test public void selectionChecksEntireSetIncludingAfterMatch()throws Exception{
        PublicTask t=PublicTask.parse(lease(),NOW);
        assertNull(Probe.choose(t,Arrays.asList(PublicTask.parseIp("8.8.8.8"),PublicTask.parseIp("127.0.0.1"))));
        assertNull(Probe.choose(t,Collections.singletonList(PublicTask.parseIp("9.9.9.9"))));
        assertEquals("8.8.8.8",Probe.choose(t,Arrays.asList(PublicTask.parseIp("2606:4700:4700::1111"),PublicTask.parseIp("8.8.8.8"))).getHostAddress());
    }
    static byte[] rr(int owner,int type,byte[] data)throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(out);
        d.writeShort(owner);d.writeShort(type);d.writeShort(1);d.writeInt(60);d.writeShort(data.length);d.write(data);return out.toByteArray();
    }
    static byte[] reply(String name,int type,byte[]... answers)throws Exception{
        byte[] q=Probe.question(name,type);q[2]=(byte)0x81;q[3]=(byte)0x80;q[7]=(byte)answers.length;
        ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(q);for(byte[] a:answers)out.write(a);return out.toByteArray();
    }
    static byte[] txt(String... chunks)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(String s:chunks){byte[] b=s.getBytes(StandardCharsets.US_ASCII);out.write(b.length);out.write(b);}return out.toByteArray();
    }
    @Test public void ownerConsentIsExactAndBoundToTheQuestion()throws Exception{
        String q="_lizercool-radar-public.authorized.example.org";
        byte[] packet=reply(q,16,rr(0xc00c,16,txt("lizercool-","radar-public=allow")));
        assertTrue(Probe.decode(packet,q,16).consent);
        assertThrows(IOException.class,()->Probe.decode(packet,"_lizercool-radar-public.elsewhere.org",16));
        assertFalse(Probe.decode(reply(q,16,rr(0xc00c,16,txt(" lizercool-radar-public=allow"))),q,16).consent);
        // Pointer into the question refers to parent (without proof label), not proof owner.
        assertFalse(Probe.decode(reply(q,16,rr(0xc000+12+1+"_lizercool-radar-public".length(),16,txt("lizercool-radar-public=allow"))),q,16).consent);
        packet[2]|=2;assertThrows(IOException.class,()->Probe.decode(packet,q,16)); // truncated
    }
    @Test public void rejectIncompleteAuthorityAndUnexpectedTailBeforeTrustingProof()throws Exception{
        String q="_lizercool-radar-public.authorized.example.org";
        byte[] proof=reply(q,16,rr(0xc00c,16,txt("lizercool-radar-public=allow")));
        byte[] truncated=proof.clone();truncated[9]=1;
        assertThrows(IOException.class,()->Probe.decode(truncated,q,16));
        byte[] trailing=Arrays.copyOf(proof,proof.length+3);
        assertThrows(IOException.class,()->Probe.decode(trailing,q,16));
        byte[] additional=reply(q,16,rr(0xc00c,16,txt("lizercool-radar-public=allow")));
        additional[7]=0;additional[11]=1;
        assertFalse(Probe.decode(additional,q,16).consent);
    }
    @Test public void addressWireDoesNotNormalizeMappedOrPrivateAddresses()throws Exception{
        String q="authorized.example.org";
        assertEquals("8.8.8.8",Probe.decode(reply(q,1,rr(0xc00c,1,new byte[]{8,8,8,8})),q,1).addresses.get(0).getHostAddress());
        byte[] mapped=new byte[16];mapped[10]=mapped[11]=(byte)255;mapped[15]=1;
        assertThrows(IOException.class,()->Probe.decode(reply(q,28,rr(0xc00c,28,mapped)),q,28));
        assertThrows(IOException.class,()->Probe.decode(reply(q,1,rr(0xc00c,1,new byte[]{8,8,8,8}),rr(0xc00c,1,new byte[]{127,0,0,1})),q,1));
        assertThrows(IOException.class,()->Probe.decode(reply(q,1,rr(0xffff,1,new byte[]{1,2,3,4})),q,1));
    }
    @Test public void headOnlyAndNoRedirectOrBodyConsumption()throws Exception{
        String fixed=new String(Probe.head("authorized.example.org"),StandardCharsets.US_ASCII);
        assertEquals("HEAD / HTTP/1.1\r\nHost: authorized.example.org\r\nUser-Agent: LizerCool-Radar/1.0\r\nConnection: close\r\n\r\n",fixed);
        ByteArrayInputStream in=new ByteArrayInputStream("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1/private\r\n\r\nSECRET".getBytes(StandardCharsets.US_ASCII));
        assertEquals(302,Probe.readHead(in));assertEquals('S',in.read());
        assertThrows(IOException.class,()->Probe.readHead(new ByteArrayInputStream("HTTP/1.1 600 Broken\r\n\r\n".getBytes(StandardCharsets.US_ASCII))));
        assertThrows(IOException.class,()->Probe.readHead(new ByteArrayInputStream("HTTP/1.1 200 OK\n\n".getBytes(StandardCharsets.US_ASCII))));
        assertThrows(IOException.class,()->Probe.readHead(new ByteArrayInputStream(new byte[16385])));
    }
}
