package com.lizercool.radar;

import android.content.Context;
import java.io.*;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Anonymous signed-APK channel, intentionally isolated from Radar enrollment and measurement. */
final class UpdateFeed {
    static final String BASE="https://raw.githubusercontent.com/termux461/lizercool-radar/android-updates/updates/";
    private static final int MANIFEST_LIMIT=8192;
    static final long DAY=TimeUnit.DAYS.toMillis(1);
    static final long RETRY_DELAY=TimeUnit.MINUTES.toMillis(15);
    interface Open { HttpsURLConnection connect(URL url) throws IOException; }
    interface Policy { void check() throws IOException; }
    private final Open opener;
    private final Policy policy;
    private boolean cancelled;
    private HttpsURLConnection active;
    UpdateFeed(Open opener) { this(opener,()->{}); }
    UpdateFeed(Open opener,Policy policy){this.opener=opener;this.policy=policy;}
    private static boolean elapsed(long now,long last,long interval){return last<=0 || now<last || now-last>=interval;}
    static boolean due(long now,long lastSuccess,long lastAttempt){
        return elapsed(now,lastSuccess,DAY) && elapsed(now,lastAttempt,RETRY_DELAY);
    }

    static final class Release {
        final int versionCode;
        final String versionName, sha256, apk;
        final long size;
        private Release(int v,String n,long s,String h,String a){versionCode=v;versionName=n;size=s;sha256=h;apk=a;}
    }
    // The publication format is a tiny flat JSON object. Its legal keys/values require
    // no Unicode, escapes, floats, exponents, negatives or nulls. Reject duplicates and
    // do not coerce types (Android's permissive org.json reader would do both).
    private static final String WS="[ \\t\\n\\r]*";
    private static final Pattern MEMBER=Pattern.compile(WS+"\"([A-Za-z][A-Za-z0-9]*)\""+WS+":"+WS+"(?:\"([A-Za-z0-9.\\-]{1,64})\"|([1-9][0-9]{0,18}))"+WS);
    private static final Pattern SEMVER=Pattern.compile("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)");
    static Release parse(String source) throws IOException {
        if(source==null || source.length()>MANIFEST_LIMIT)throw invalid();
        // trim only JSON whitespace, not arbitrary control bytes
        int start=0,end=source.length();while(start<end && whitespace(source.charAt(start)))start++;
        while(end>start && whitespace(source.charAt(end-1)))end--;
        if(end-start<2 || source.charAt(start++)!='{' || source.charAt(--end)!='}')throw invalid();
        Map<String,String> fields=new HashMap<>();
        Matcher member=MEMBER.matcher(source);
        for(int i=0;i<5;i++){
            member.region(start,end);
            if(!member.lookingAt())throw invalid();
            String key=member.group(1);
            boolean numeric=key.equals("size") || key.equals("versionCode");
            if(!numeric && !key.equals("versionName") && !key.equals("sha256") && !key.equals("apk"))throw invalid();
            String value=member.group(numeric?3:2);
            if(value==null || fields.put(key,value)!=null)throw invalid();
            start=member.end();
            if(i<4 && (start>=end || source.charAt(start++)!=','))throw invalid();
        }
        if(start!=end)throw invalid();
        try {
            int code=Integer.parseInt(fields.get("versionCode"));
            long size=Long.parseLong(fields.get("size"));
            String name=fields.get("versionName"), hash=fields.get("sha256"), file=fields.get("apk");
            if(size<1 || size>UpdateApkVerifier.MAX_APK_BYTES || !SEMVER.matcher(name).matches() ||
                    !hash.matches("[0-9a-f]{64}") || !file.equals("radar-"+code+".apk"))throw invalid();
            return new Release(code,name,size,hash,file);
        } catch(NumberFormatException ex){throw invalid();}
    }
    private static boolean whitespace(char c){return c==' ' || c=='\n' || c=='\r' || c=='\t';}
    private static IOException invalid(){return new IOException("Invalid update manifest");}
    synchronized void cancel(){cancelled=true;if(active!=null)active.disconnect();}
    private synchronized void attach(HttpsURLConnection c) throws IOException {
        if(cancelled || Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(active!=null)throw new IOException("Update connection is busy");
        active=c;
    }
    private synchronized void detach(HttpsURLConnection c){if(active==c)active=null;}
    private synchronized boolean cancelled(){return cancelled || Thread.currentThread().isInterrupted();}
    private interface Consume<T>{T read(InputStream in) throws IOException;}
    private <T>T fetch(String file,long limit,boolean manifest,Consume<T> receive) throws IOException {
        if(cancelled())throw new InterruptedIOException(); policy.check();
        if(java.net.CookieHandler.getDefault()!=null)throw new IOException("Shared cookies not permitted");
        HttpsURLConnection c=opener.connect(new URL(BASE+file));
        try {
            attach(c);
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setAllowUserInteraction(false);c.setRequestProperty("User-Agent","LizerCool-Radar-Update/1");
            c.setRequestMethod("GET");c.setConnectTimeout(10000);c.setReadTimeout(12000);
            c.setRequestProperty("Accept-Encoding","identity");
            c.setRequestProperty("Accept",manifest?"application/json":"application/octet-stream");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(manifest?25:300);
            if(c.getResponseCode()!=200)throw new IOException("Update channel unavailable");
            long n=c.getContentLengthLong(); String coding=c.getHeaderField("Content-Encoding");
            if(n>limit || (n>=0 && !manifest && n!=limit) || c.getHeaderField("Content-Range")!=null ||
                    (coding!=null && !coding.equalsIgnoreCase("identity")))throw new IOException("Invalid update response");
            try(InputStream raw=c.getInputStream()) {
                InputStream bounded=new FilterInputStream(raw) {
                    private long count,nextPolicy;
                    private void before() throws IOException {
                        long now=System.nanoTime();
                        if(cancelled() || now-deadline>=0)throw new InterruptedIOException("Update request stopped");
                        if(nextPolicy==0 || now-nextPolicy>=0) { policy.check();nextPolicy=now+TimeUnit.SECONDS.toNanos(1); }
                    }
                    private void counted(int n) throws IOException {if(n>0 && (count+=n)>limit)throw new IOException("Update response too large");}
                    @Override public int read(byte[] b,int o,int l)throws IOException{before();int r=super.read(b,o,l);counted(r);return r;}
                    @Override public int read()throws IOException{before();int r=super.read();counted(r<0?0:1);return r;}
                };
                return receive.read(bounded);
            }
        } finally {detach(c);c.disconnect();}
    }
    Release latest() throws IOException {
        return fetch("latest.json",MANIFEST_LIMIT,true,in->{
            ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] chunk=new byte[2048];
            for(int n;(n=in.read(chunk))!=-1;){if(n==0)throw invalid();b.write(chunk,0,n);}
            return parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b.toByteArray())).toString());
        });
    }
    UpdateApkVerifier.VerifiedApk download(Context c,Release r) throws IOException {
        // r.apk comes only from parse(), never an arbitrary URI or path.
        return fetch(r.apk,r.size,false,in->UpdateApkVerifier.stage(c,in,r.size,r.sha256,r.versionCode));
    }
}
