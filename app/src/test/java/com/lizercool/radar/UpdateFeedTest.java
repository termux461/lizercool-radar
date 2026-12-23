package com.lizercool.radar;

import static org.junit.Assert.*;
import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import java.security.cert.Certificate;

public class UpdateFeedTest {
    private static final String HASH = new String(new char[64]).replace('\0', 'a');
    static final String DOC = "{\n \"versionCode\": 2, \"versionName\":\"0.1.1\",\"size\":42,\"sha256\":\""+HASH+"\",\"apk\":\"radar-2.apk\"\n}";
    interface Attempt { void run() throws Exception; }
    static void bad(Attempt block) throws Exception {
        try { block.run(); fail("accepted invalid update"); } catch(IOException expected) { }
    }
    @Test public void publisherManifestStrictlyValidated() throws Exception {
        UpdateFeed.Release r=UpdateFeed.parse(DOC);
        assertEquals(2, r.versionCode); assertEquals(42, r.size); assertEquals("0.1.1",r.versionName);
        assertEquals("radar-2.apk",r.apk); assertEquals(HASH,r.sha256);
        for(String invalid : new String[]{DOC+"x", DOC.replace("42","0"),DOC.replace("42","67108865"),
                DOC.replace("42","42.0"),DOC.replace("42","\"42\""),DOC.replace("42","042"),
                DOC.replace("42","1e3"),DOC.replace("2,","2147483648,"),DOC.replace("2,","2,\"versionCode\":3,"),
                DOC.replace("0.1.1","00.1.1"),DOC.replace("radar-2.apk","radar-3.apk"),
                DOC.replace("radar-2.apk","../radar-2.apk"),DOC.replace("radar-2.apk","https://example.org/radar-2.apk"),
                DOC.replace(HASH,HASH.toUpperCase(java.util.Locale.ROOT)),DOC.replace("\"size\":42,",""),DOC.replace("2,","2,\"url\":\"other\","),
                DOC.replace("2,","2,,"),DOC.replace("apk\"","a\\u0070k\""),DOC.replace("\n}"," ,}"),DOC.replace("\n}","},{}")}) {
            bad(()->UpdateFeed.parse(invalid));
        }
    }
    @Test public void checksOnlyOncePerDayUnlessManuallyRequested() {
        long day=86400000L, retry=900000L;
        assertTrue(UpdateFeed.due(100,0,0));
        assertFalse(UpdateFeed.due(120,100,100)); assertTrue(UpdateFeed.due(day+100,100,100));
        assertTrue(UpdateFeed.due(80,100,100)); // recover from future wall clock
        // Transient error/cancellation: not a success, retry after 15 min, not 24 hours.
        assertFalse(UpdateFeed.due(retry+99,0,100)); assertTrue(UpdateFeed.due(retry+100,0,100));
        // A successful check still throttles for a day regardless of attempt age.
        assertFalse(UpdateFeed.due(day+99,100,100));
    }
    static class Fake extends HttpsURLConnection {
        byte[] body; int status=200; boolean closed=false; long declared=-1;
        String coding=null;
        Fake(URL u,String s){super(u);body=s.getBytes(StandardCharsets.UTF_8);}
        public int getResponseCode(){return status;} public long getContentLengthLong(){return declared;}
        public String getHeaderField(String s){return "Content-Encoding".equalsIgnoreCase(s)?coding:null;}
        public InputStream getInputStream(){return new ByteArrayInputStream(body);}
        public void connect(){} public void disconnect(){closed=true;} public boolean usingProxy(){return false;}
        public Certificate[] getServerCertificates(){return null;} public Certificate[] getLocalCertificates(){return null;}
        public String getCipherSuite(){return null;}
    }
    @Test public void apkUsesSamePublicBranchAndRejectsWrongLengthBeforeStaging() throws Exception {
        UpdateFeed.Release release=UpdateFeed.parse(DOC);
        final Fake[] cell={null};
        UpdateFeed f=new UpdateFeed(url->{
            assertEquals("https://raw.githubusercontent.com/termux461/lizercool-radar/android-updates/updates/radar-2.apk",url.toExternalForm());
            cell[0]=new Fake(url,"");cell[0].declared=release.size-1;return cell[0];
        });
        bad(()->f.download(null,release)); // response rejected before touching Context
        assertTrue(cell[0].closed); assertFalse(cell[0].getInstanceFollowRedirects());
        assertNull(cell[0].getRequestProperty("Authorization"));
    }
    @Test public void fetchUsesOnlyManifestUrlAndRejectsRedirectsAndLargeBodies() throws Exception {
        for(int status:new int[]{200,301,302,307,308,304,403,404,206}){
            final Fake[] last={null};
            UpdateFeed f=new UpdateFeed(url->{assertEquals("https://raw.githubusercontent.com/termux461/lizercool-radar/android-updates/updates/latest.json",url.toString()); Fake c=new Fake(url,DOC);c.status=status;return last[0]=c;});
            if(status==200) assertEquals(2,f.latest().versionCode); else bad(f::latest);
            assertTrue(last[0].closed); assertFalse(last[0].getInstanceFollowRedirects()); assertFalse(last[0].getUseCaches());
            assertEquals("identity",last[0].getRequestProperty("Accept-Encoding")); assertNull(last[0].getRequestProperty("Authorization"));
            assertEquals("LizerCool-Radar-Update/1",last[0].getRequestProperty("User-Agent"));
        }
        bad(()->new UpdateFeed(url->{Fake c=new Fake(url,DOC);c.declared=8193;return c;}).latest());
        bad(()->new UpdateFeed(url->{Fake c=new Fake(url,DOC);c.body=new byte[8193];return c;}).latest());
        bad(()->new UpdateFeed(url->{Fake c=new Fake(url,DOC);c.coding="gzip";return c;}).latest());
    }
}
