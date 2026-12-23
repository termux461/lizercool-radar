package com.lizercool.radar;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** The only instruction the volunteer accepts. Never interpret a task as a URL or command. */
public final class PublicTask {
    public final long checkId, catalogTargetId, leaseUntilMs;
    public final String leaseId, host, kind;
    public final int port;
    final Set<InetAddress> pins;
    private PublicTask(long c,long t,long e,String l,String h,String k,int p,Set<InetAddress> pins) {
        checkId=c; catalogTargetId=t; leaseUntilMs=e; leaseId=l; host=h; kind=k; port=p;
        this.pins=Collections.unmodifiableSet(pins);
    }
    private static final Set<String> KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "check_id","catalog_target_id","lease_id","lease_until","host","kind","port","public_ips",
            "metrics_version","public_web","scope")));
    private static final String[] SPECIAL={"local","localhost","internal","arpa","example","invalid","test","lan","home","localdomain","alt","onion"};
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("inadmissible public task"); }
    private static long number(JSONObject j,String key) {
        Object o=j.opt(key);
        if (!(o instanceof Integer || o instanceof Long)) throw invalid();
        long n=((Number)o).longValue();
        if(n<=0) throw invalid();
        return n;
    }
    private static String string(JSONObject j,String key) {
        Object o=j.opt(key);
        if (!(o instanceof String)) throw invalid();
        return (String)o;
    }
    public static PublicTask parse(JSONObject j,long nowMs) {
        if(j==null || j.length()!=KEYS.size()) throw invalid();
        for(String k:KEYS) if(!j.has(k)) throw invalid();
        long check=number(j,"check_id"),target=number(j,"catalog_target_id");
        if(number(j,"metrics_version")!=1 || !Boolean.TRUE.equals(j.opt("public_web")) ||
                !"public_web".equals(j.opt("scope"))) throw invalid();
        String lease=string(j,"lease_id"),h=string(j,"host"),k=string(j,"kind"),until=string(j,"lease_until");
        if(!lease.matches("[0-9a-f]{64}") || !validHost(h) || until.length()>36 ||
                !until.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})")) throw invalid();
        long exp; try{exp=Instant.parse(until).toEpochMilli();}catch(DateTimeParseException|ArithmeticException e){throw invalid();}
        if(exp<=nowMs || exp-nowMs>300_000) throw invalid();
        long port=number(j,"port");
        if(!(("dns".equals(k) && port==53) || ("http".equals(k) && port==80) ||
                (("https".equals(k)||"tls".equals(k)) && port==443))) throw invalid();
        JSONArray ips=j.optJSONArray("public_ips");
        if(ips==null || ips.length()<1 || ips.length()>8) throw invalid();
        Set<InetAddress> pins=new HashSet<>();
        for(int i=0;i<ips.length();i++) {
            Object s=ips.opt(i);
            if(!(s instanceof String)) throw invalid();
            InetAddress ip=parseIp((String)s);
            if(ip==null || !isPublic(ip.getAddress()) || !pins.add(ip)) throw invalid();
        }
        return new PublicTask(check,target,exp,lease,h,k,(int)port,pins);
    }
    static boolean validHost(String s) {
        if(s==null || s.length()>253 || !s.contains(".") || s.endsWith(".")) return false;
        String[] parts=s.split("\\.",-1);
        for(String l:parts) if(!l.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) return false;
        String tld=parts[parts.length-1];
        if(tld.matches("[0-9]+|0x[0-9a-f]+")) return false;
        for(String suffix:SPECIAL) if(tld.equals(suffix)) return false;
        return true;
    }
    /** Never resolve names. Java's IPv6 decoder is entered ONLY for a numeric colon literal. */
    static InetAddress parseIp(String s) {
        if(s==null || s.isEmpty() || s.length()>45) return null;
        try {
            if(s.indexOf(':')>=0) {
                if(!s.matches("[0-9A-Fa-f:]+")) return null;
                InetAddress a=InetAddress.getByName(s);
                return a.getAddress().length==16?a:null;
            }
            String[] p=s.split("\\.",-1); if(p.length!=4) return null;
            byte[] b=new byte[4];
            for(int i=0;i<4;i++){if(!p[i].matches("0|[1-9][0-9]{0,2}"))return null;
                int v=Integer.parseInt(p[i]); if(v>255)return null; b[i]=(byte)v;}
            return InetAddress.getByAddress(b);
        } catch (UnknownHostException e) {return null;}
    }
    static boolean isPublic(byte[] b) {
        if(b==null) return false;
        if(b.length==16){
            int a=b[0]&255,c=b[1]&255,d=b[2]&255,e=b[3]&255;
            return (a&0xe0)==0x20 && !(a==0x20 && c==1 && (d<=1 || d==0xd && e==0xb8)) &&
                    !(a==0x20 && c==2) && !(a==0x3f && c==0xff && (d&0xf0)==0);
        }
        if(b.length!=4)return false;
        int a=b[0]&255,c=b[1]&255,d=b[2]&255,e=b[3]&255;
        return a!=0 && a!=10 && a!=127 && a<224 && !(a==100 && c>=64 && c<=127) &&
                !(a==169&&c==254) && !(a==172&&c>=16&&c<=31) &&
                !(a==192&&(c==168 || c==0&&(d==0||d==2) || c==88&&d==99)) &&
                !(a==198&&(c==18||c==19||c==51&&d==100)) && !(a==203&&c==0&&d==113) &&
                !(a==168&&c==63&&d==129&&e==16);
    }
}
