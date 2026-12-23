package com.lizercool.radar;

import android.net.DnsResolver;
import android.net.Network;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import org.json.JSONObject;
import org.json.JSONException;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.*;

/** One bounded observation on the same Android Network. No URL/HTTP engine/proxy/redirect fallback. */
public final class Probe {
    private Probe(){}
    public interface Budget {
        /** Durable, non-refundable before any DNS lookup; rejects repeated lease/host/day budget. */
        boolean begin(String host);
        /** Durable binding from the preceding reservation; at most once per IP per hour. */
        boolean bind(String host,String canonicalIp);
        /** Must check local opt-in, current network and policy immediately before each stage. */
        boolean allowed();
    }
    public static boolean supported(){return Build.VERSION.SDK_INT>=29;}
    private static final int WIRE_LIMIT=16384;
    private static final byte[] TXT_MARKER="lizercool-radar-public=allow".getBytes(StandardCharsets.US_ASCII);
    private static final ScheduledExecutorService WATCH=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"radar-probe-deadline");t.setDaemon(true);return t;});
    private static final class Denied extends IOException {private static final long serialVersionUID=1L;}
    private static final class Stop implements AutoCloseable {
        final CancellationSignal external, dns=new CancellationSignal(); final PublicTask t; final Budget budget;
        final long end; final AtomicReference<Socket> socket=new AtomicReference<>(); final ScheduledFuture<?> alarm;
        Stop(PublicTask t,Budget budget,CancellationSignal cancel) {
            this.t=t; this.budget=budget; external=cancel;
            long span=Math.max(0,Math.min(10000,t.leaseUntilMs-System.currentTimeMillis()));
            end=SystemClock.elapsedRealtime()+span;
            cancel.setOnCancelListener(this::interrupt);
            alarm=WATCH.schedule(this::interrupt,span,TimeUnit.MILLISECONDS);
        }
        void interrupt(){dns.cancel(); Socket c=socket.get(); if(c!=null) try{c.close();}catch(IOException ignored){} }
        int left() throws IOException {
            if(external.isCanceled() || Thread.currentThread().isInterrupted() || !budget.allowed() || System.currentTimeMillis()>=t.leaseUntilMs)throw new Denied();
            long rem=end-SystemClock.elapsedRealtime();
            if(rem<=0||dns.isCanceled())throw new SocketTimeoutException();
            return (int) Math.max(1,rem);
        }
        public void close(){alarm.cancel(false);external.setOnCancelListener(null);interrupt();}
    }
    /** Consumes a validated lease, returns a bounded, privacy-preserving report or null when not admissible. Worker thread only. */
    public static JSONObject run(Network network,PublicTask task,CancellationSignal cancel,Budget budget) {
        if(!supported() || network==null || task==null || cancel==null || budget==null || cancel.isCanceled() ||
                task.leaseUntilMs<=System.currentTimeMillis() || !budget.allowed() || !budget.begin(task.host)) return null;
        long start=SystemClock.elapsedRealtime(); JSONObject m=new JSONObject(); String stage="proof"; long phase=start;
        try(Stop s=new Stop(task,budget,cancel)) {
            try {
                final String proofName="_lizercool-radar-public."+task.host;
                if(!lookup(network,proofName,16,s).consent) return null;
                stage="dns"; phase=SystemClock.elapsedRealtime();
                List<InetAddress> addresses=new ArrayList<>();
                addresses.addAll(lookup(network,task.host,1,s).addresses);
                addresses.addAll(lookup(network,task.host,28,s).addresses);
                m.put("dns_ms",since(phase));
                if(addresses.isEmpty())throw new IOException();
                InetAddress pin=choose(task,addresses);
                if(pin==null || !budget.bind(task.host,pin.getHostAddress()))return null;
                s.left();
                if(!"dns".equals(task.kind)){
                    stage="connect"; phase=SystemClock.elapsedRealtime();
                    // Do not use ProxySelector or introduce a second hostname resolution.
                    Socket raw=new Socket(Proxy.NO_PROXY);
                    s.socket.set(raw);
                    try(raw){
                        s.left(); network.bindSocket(raw);
                        raw.connect(new InetSocketAddress(pin,task.port),s.left());raw.setSoTimeout(s.left());
                        m.put("connect_ms",since(phase));Socket stream=raw;
                        if(!"http".equals(task.kind)){
                            stage="tls"; phase=SystemClock.elapsedRealtime();s.left();
                            SSLSocket ssl=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(raw,task.host,task.port,true);
                            stream=ssl;
                            try {
                                configureTls(ssl,task.host);ssl.setSoTimeout(s.left());ssl.startHandshake();
                                m.put("tls_ms",since(phase));SSLSession session=ssl.getSession();
                                String ver="TLSv1.3".equals(session.getProtocol())?"1.3":"TLSv1.2".equals(session.getProtocol())?"1.2":null;
                                if(ver==null)throw new SSLException("TLS version");
                                m.put("tls_version",ver);
                                long days=(((X509Certificate)session.getPeerCertificates()[0]).getNotAfter().getTime()-System.currentTimeMillis())/86400000L;
                                if(days>=-36600&&days<=36600)m.put("tls_days_left",days);
                                if("https".equals(task.kind)){stage="http";phase=SystemClock.elapsedRealtime();recordHead(stream,task,s,m,phase);}
                            } finally {try{ssl.close();}catch(IOException ignored){}}
                        } else {stage="http";phase=SystemClock.elapsedRealtime();recordHead(stream,task,s,m,phase);}
                    }
                }
                s.left();
            } catch (Denied e){return null;}
            catch(IOException e){
                if("proof".equals(stage)||cancel.isCanceled()||!budget.allowed()||System.currentTimeMillis()>=task.leaseUntilMs) return null;
                if(!m.has(stage+"_ms"))m.put(stage+"_ms",since(phase));
                String code=stage+((e instanceof SocketTimeoutException || SystemClock.elapsedRealtime()>=s.end)?"_timeout":"_failed");
                if("tls".equals(stage) && certError(e))code="tls_certificate";
                m.put("error_code",code);
            }
            if(cancel.isCanceled() || !budget.allowed() || System.currentTimeMillis()>=task.leaseUntilMs)return null;
            return new JSONObject().put("check_id",task.checkId).put("lease_id",task.leaseId)
                    .put("ok",!m.has("error_code")).put("latency_ms",since(start)).put("metrics",m);
        } catch (JSONException|RuntimeException e) {return null;}
    }
    static InetAddress choose(PublicTask t,List<InetAddress> answers) {
        if(answers.isEmpty() || answers.size()>64)return null;
        InetAddress first=null;
        for(InetAddress a:answers){
            if(a==null || !PublicTask.isPublic(a.getAddress()))return null;
            if(t.pins.contains(a) && (first==null || first instanceof Inet6Address && a instanceof Inet4Address))first=a;
        }
        return first;
    }
    private static void configureTls(SSLSocket ssl,String host)throws IOException{
        List<String> use=new ArrayList<>();
        for(String p:ssl.getEnabledProtocols())if("TLSv1.2".equals(p)||"TLSv1.3".equals(p))use.add(p);
        if(use.isEmpty())throw new SSLException("No suitable protocol");
        ssl.setEnabledProtocols(use.toArray(new String[0]));
        SSLParameters p=ssl.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");
        p.setServerNames(Collections.singletonList(new SNIHostName(host)));
        ssl.setSSLParameters(p);
    }
    private static boolean certError(Throwable e){
        for(int i=0;e!=null && i<8;i++,e=e.getCause())if(e instanceof CertificateException||e instanceof SSLPeerUnverifiedException)return true;
        return false;
    }
    private static long since(long n){return Math.min(30000,Math.max(0,SystemClock.elapsedRealtime()-n));}
    static byte[] head(String host){
        if(!PublicTask.validHost(host)) throw new IllegalArgumentException("invalid host");
        return ("HEAD / HTTP/1.1\r\nHost: "+host+"\r\nUser-Agent: LizerCool-Radar/1.0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
    }
    private static void recordHead(Socket sock,PublicTask t,Stop s,JSONObject m,long phase)throws IOException,JSONException {
        sock.setSoTimeout(s.left());sock.getOutputStream().write(head(t.host));
        int code=readHead(sock.getInputStream());s.left();
        m.put("http_ms",since(phase));m.put("http_status",code);if(code>=400)m.put("error_code","http_status");
    }
    /** With HEAD we need only the status and header terminator; never read a response body. */
    static int readHead(InputStream in)throws IOException{
        StringBuilder first=new StringBuilder();int code=0,last=0,line=0;
        for(int n=0;n<WIRE_LIMIT;n++){
            int v=in.read();if(v<0)throw new EOFException();
            if(last==13 && v!=10 || v==10 && last!=13)throw new IOException();
            if(v==10) {
                if(code==0){
                    String s=first.toString();
                    if(!s.matches("HTTP/1\\.[01] [2-5][0-9]{2}(?:[ \\t].*)?")) throw new IOException();
                    code=Integer.parseInt(s.substring(9,12));
                } else if(line==1)return code;
                line=0;
            } else {
                if(v!=13 && (v<32 && v!=9 || v==127))throw new IOException();
                if(++line>8192)throw new IOException();
                if(code==0 && v!=13)first.append((char)v);
            }
            last=v;
        }
        throw new IOException();
    }
    /** OS DNS resolver preserves selected network and Private DNS policy. No handcrafted network transport. */
    @android.annotation.TargetApi(29)
    // Android documents flags as a bitmask; lint models the rawQuery parameter as a single enum.
    @android.annotation.SuppressLint("WrongConstant")
    private static DnsAnswer lookup(Network net,String name,int type,Stop s)throws IOException{
        s.left();
        byte[] q=question(name,type);CompletableFuture<byte[]> response=new CompletableFuture<>();
        DnsResolver.getInstance().rawQuery(net,q,DnsResolver.FLAG_NO_RETRY|DnsResolver.FLAG_NO_CACHE_LOOKUP|DnsResolver.FLAG_NO_CACHE_STORE,
            Runnable::run,s.dns,new DnsResolver.Callback<byte[]>() {
                public void onAnswer(byte[] bytes,int rcode){if(rcode==0||rcode==3)response.complete(bytes);else response.completeExceptionally(new IOException());}
                public void onError(DnsResolver.DnsException error){response.completeExceptionally(new IOException());}
            });
        // CancellationSignal may suppress callback entirely. Wake regularly on cancellation.
        for(;;) {
            int rem=s.left();
            try{return decode(response.get(Math.min(100,rem),TimeUnit.MILLISECONDS),name,type);}
            catch(TimeoutException e){/* Inspect consent, cancellation and absolute deadline on next turn. */}
            catch(ExecutionException e){throw new IOException();}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new Denied();}
        }
    }
    static byte[] question(String name,int type)throws IOException {
        ByteArrayOutputStream b=new ByteArrayOutputStream(); DataOutputStream d=new DataOutputStream(b);
        d.writeShort(ThreadLocalRandom.current().nextInt(65536)); d.writeShort(0x0100); d.writeShort(1);
        d.writeShort(0);d.writeShort(0);d.writeShort(0);
        for(String l:name.split("\\.",-1)){byte[] a=l.getBytes(StandardCharsets.US_ASCII); if(a.length==0||a.length>63)throw new Denied(); d.writeByte(a.length);d.write(a);}
        if(b.size()-12>=255)throw new Denied();d.writeByte(0);d.writeShort(type);d.writeShort(1);return b.toByteArray();
    }
    static final class DnsAnswer {
        final List<InetAddress> addresses=new ArrayList<>(); boolean consent;
    }
    private static final class Reader {
        final byte[] b;int at;
        Reader(byte[] b){this.b=b;}
        int octet()throws IOException {if(at>=b.length)throw new EOFException();return b[at++]&255;}
        int word() throws IOException {return octet()*256+octet();}
        void skip(int n)throws IOException {if(n<0||at+n>b.length)throw new EOFException();at+=n;}
        String name()throws IOException {
            int p=at,end=-1,labels=0,jumps=0; StringBuilder sb=new StringBuilder();
            while(p<b.length){
                int k=b[p++]&255;
                if(k==0){at=end>=0?end:p;return sb.toString();}
                if((k&192)==192){
                    if(p>=b.length||++jumps>32)throw new IOException();
                    int ptr=(k&63)*256+(b[p++]&255);if(ptr>=p-2 || ptr<12)throw new IOException();
                    if(end<0)end=p;
                    p=ptr;continue;
                }
                if(k>63||p+k>b.length||++labels>127)throw new IOException();
                if(sb.length()>0)sb.append('.');
                for(int i=0;i<k;i++){int c=b[p++]&255;
                    if(!(c>=48&&c<=57||c>=65&&c<=90||c>=97&&c<=122||c==45||c==95))throw new IOException();
                    sb.append((char)(c>=65&&c<=90?c+32:c));}
                if(sb.length()>253)throw new IOException();
            }
            throw new EOFException();
        }
    }
    /** Strict sizes, exact query/owner RRset, no authority/additional data as proof. */
    static DnsAnswer decode(byte[] packet,String expected,int kind)throws IOException {
        if(packet==null||packet.length<12||packet.length>WIRE_LIMIT)throw new IOException();
        Reader r=new Reader(packet);r.skip(2);
        int flags=r.word(),qd=r.word(),an=r.word(),ns=r.word(),ar=r.word();
        // QR=1, standard opcode, complete, no reserved bit. AD/CD/RD/RA/AA may be set.
        if((flags&0xfa40)!=0x8000 || qd!=1 || an>64 || ns+ar>96 || !r.name().equals(expected) || r.word()!=kind || r.word()!=1)throw new IOException();
        int rc=flags&15; if(rc!=0 && rc!=3)throw new IOException();
        DnsAnswer out=new DnsAnswer();
        Map<String,String> alias=new HashMap<>();Map<String,List<byte[]>> data=new HashMap<>();
        for(int i=0;i<an;i++){
            String owner=r.name();int type=r.word(),cl=r.word();r.skip(4);int len=r.word(),start=r.at;
            if(start+len>packet.length)throw new IOException();
            if(cl==1 && type==5){
                String dst=r.name();if(r.at!=start+len || alias.put(owner,dst)!=null)throw new IOException();
            }else{
                if(cl==1&&type==kind){
                    byte[] value=Arrays.copyOfRange(packet,start,start+len);
                    if((type==1 && len!=4)||(type==28&&len!=16))throw new IOException();
                    if(type!=16 && !PublicTask.isPublic(value))throw new Denied();
                    data.computeIfAbsent(owner,x->new ArrayList<>()).add(value);
                }
                r.skip(len);
            }
        }
        // Never use authority/additional RRs as permission or pins; still validate their wire
        // boundaries before accepting the answer. Otherwise a truncated packet can look valid.
        for(int i=0;i<ns+ar;i++){r.name();r.skip(8);int len=r.word();r.skip(len);}
        if(r.at!=packet.length)throw new IOException();
        if(rc==3)return out;
        String owner=expected;Set<String> seen=new HashSet<>();
        while(alias.containsKey(owner)){
            if(!seen.add(owner)||data.containsKey(owner)||seen.size()>12)throw new IOException();
            owner=alias.get(owner);
            // Only accept explicit, public name chains. Do not dispatch additional resolutions.
            if(!PublicTask.validHost(owner))throw new Denied();
        }
        List<byte[]> entries=data.get(owner);if(entries==null)return out;
        if(kind==16&&entries.size()>32)throw new Denied();
        for(byte[] a:entries){
            if(kind!=16){out.addresses.add(InetAddress.getByAddress(a));continue;}
            ByteArrayOutputStream txt=new ByteArrayOutputStream();
            for(int i=0;i<a.length;){int n=a[i++]&255;if(n>a.length-i)throw new IOException();txt.write(a,i,n);i+=n;}
            if(Arrays.equals(txt.toByteArray(),TXT_MARKER))out.consent=true;
        }
        return out;
    }
}
