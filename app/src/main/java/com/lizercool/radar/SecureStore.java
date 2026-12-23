package com.lizercool.radar;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.Os;
import android.system.OsConstants;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Private, authenticated local state. All Android components run in the default
 * app process; the shared lock also covers independently constructed workers.
 * Network access is never permitted by an absent, unreadable or invalid store.
 * No data or key is exported. Call clearDevice only after confirmed deletion,
 * an explicitly invalid credential, or an explicit local-forget user action.
 */
public final class SecureStore {
    private static final Object LOCK = new Object();
    private static final String ALIAS = "com.lizercool.radar.device-state.v1";
    private static final byte[] AAD = "com.lizercool.radar/state/v1".getBytes(StandardCharsets.UTF_8);
    private static final long HOUR=3_600_000L, DAY=24*HOUR, MIB=1L<<20;
    private static final int MAX_STATE=192*1024, MAX_EVENTS=24, MAX_HISTORY=100;
    private static final SecureRandom RNG = new SecureRandom();
    public enum Failure { STORAGE_IO, KEY_UNAVAILABLE, STATE_UNREADABLE, STATE_VERSION }
    /** Carries only a non-sensitive classification; provider/parser text can contain local data. */
    public static final class StoreException extends IllegalStateException {
        private final Failure failure;
        private StoreException(Failure failure) {
            super("Защищённое хранилище Radar недоступно");
            this.failure=failure;
        }
        public Failure reason() { return failure; }
    }
    private final Context app;
    public SecureStore(Context context) { app=context.getApplicationContext(); }

    // File.exists() conflates missing data with an inaccessible directory. Only ENOENT
    // for the final entry under a real, accessible private directory means first launch.
    static long stateSize(File dir) {
        if(dir==null) throw new StoreException(Failure.STORAGE_IO);
        try {
            if(!Files.readAttributes(dir.toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isDirectory())
                throw new StoreException(Failure.STORAGE_IO);
            BasicFileAttributes state;
            try { state=Files.readAttributes(new File(dir,"radar-node.v1").toPath(),BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS); }
            catch(NoSuchFileException absent) { return -1; }
            if(!state.isRegularFile() || state.size()<29 || state.size()>MAX_STATE)
                throw new StoreException(Failure.STATE_UNREADABLE);
            return state.size();
        } catch(IOException | SecurityException e) { throw new StoreException(Failure.STORAGE_IO); }
    }
    private static String hex(byte[] a) {
        char[] chars=new char[a.length*2], h="0123456789abcdef".toCharArray();
        for(int i=0;i<a.length;i++){int b=a[i]&255; chars[2*i]=h[b>>>4]; chars[2*i+1]=h[b&15];}
        return new String(chars);
    }
    private static String hexRandom(int length) {
        byte[] a=new byte[length]; RNG.nextBytes(a); return hex(a);
    }
    private static byte[] random(int bytes){ byte[] b=new byte[bytes]; RNG.nextBytes(b); return b; }
    private static String boundedText(String s,int max) {
        if (s==null || s.length()>max || !s.equals(s.trim()) || s.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Некорректное поле");
        return s;
    }
    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        KeyStore keys=KeyStore.getInstance("AndroidKeyStore"); keys.load(null);
        Key current=keys.getKey(ALIAS,null);
        if (current instanceof SecretKey) return (SecretKey)current;
        // Never regenerate a key for an existing ciphertext: corruption/lost key is not a fresh device.
        if (!create || current!=null || keys.containsAlias(ALIAS)) throw new KeyStoreException("Ключ устройства недоступен");
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build());
        return gen.generateKey();
    }
    private JSONObject load(File file,long len) throws Exception {
        if (len==-1) return new JSONObject();
        byte[] blob=new byte[(int)len]; try(DataInputStream in=new DataInputStream(new FileInputStream(file))) {
            in.readFully(blob); if(in.read()!=-1) throw new IOException("Изменён размер хранилища");
        }
        if (blob[0]!=1) throw new StoreException(Failure.STATE_VERSION);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,blob,1,12)); c.updateAAD(AAD);
        byte[] plain;
        try { plain=c.doFinal(blob,13,blob.length-13); }
        catch(BadPaddingException e) { throw new StoreException(Failure.STATE_UNREADABLE); }
        try { return new JSONObject(new String(plain,StandardCharsets.UTF_8)); }
        finally { Arrays.fill(plain,(byte)0); }
    }
    private void save(JSONObject state,File file,boolean fresh) throws Exception {
        File newFile=new File(file.getParentFile(),"radar-node.new");
        byte[] plain=state.toString().getBytes(StandardCharsets.UTF_8);
        try {
            if(plain.length+29>MAX_STATE) throw new IOException("Превышен размер хранилища");
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key(fresh)); c.updateAAD(AAD);
            byte[] iv=c.getIV();
            if(iv.length!=12) throw new GeneralSecurityException("Недопустимый IV");
            byte[] ct=c.doFinal(plain);
            try(FileOutputStream out=new FileOutputStream(newFile)) {
                out.write(1); out.write(iv); out.write(ct); out.getFD().sync();
            }
            Os.rename(newFile.getPath(),file.getPath()); // same private directory, atomic replacement
            FileDescriptor d=Os.open(file.getParent(),OsConstants.O_RDONLY,0);
            try { Os.fsync(d); } finally { Os.close(d); }
        } finally { Arrays.fill(plain,(byte)0); }
    }
    private interface Op<T>{T run(JSONObject s) throws Exception;}
    private <T> T access(boolean write,Op<T> op){
        synchronized(LOCK){
            try {
                File dir=app.getNoBackupFilesDir();
                long len=stateSize(dir);
                File file=new File(dir,"radar-node.v1");
                JSONObject s=load(file,len);
                // A durable stop survives a failed Keystore transaction. Recovered state
                // cannot adopt its previous running generation; any later write commits this pause.
                if(PauseLatch.denied(app) && !s.optBoolean("paused",true)){stop(s);bump(s);}
                T value=op.run(s);
                if(write) save(s,file,len==-1);
                return value;
            } catch(StoreException | IllegalArgumentException ex){throw ex;}
            catch(GeneralSecurityException | ProviderException ex){throw new StoreException(Failure.KEY_UNAVAILABLE);}
            catch(org.json.JSONException ex){throw new StoreException(Failure.STATE_UNREADABLE);}
            catch(Exception ex){throw new StoreException(Failure.STORAGE_IO);}

        }
    }
    private <T> T read(Op<T> op){return access(false,op);}
    private <T> T write(Op<T> op){return access(true,op);}
    private static void bump(JSONObject s) throws Exception {
        long g=s.optLong("gen",0); if(g==Long.MAX_VALUE) throw new IOException(); s.put("gen",g+1);
    }
    private static boolean allowed(JSONObject s){
        return s.optBoolean("consent",false) && s.optBoolean("public",false) && !s.optBoolean("paused",true)
           && !s.optBoolean("delete",false) && !s.optString("token","").isEmpty() && !s.optString("origin","").isEmpty();
    }
    private static void clearPending(JSONObject s){s.remove("pending"); s.remove("until"); s.remove("pendingHost"); s.remove("pendingKind"); s.remove("pendingAt");}
    private static void stop(JSONObject s) throws Exception {
        s.put("paused",true); s.put("pauseDirty",true); clearPending(s);
    }

    public long generation(){return read(s->s.optLong("gen",0));}
    /** Applies only local response effects while other instances cannot change identity/policy. No network IO. */
    boolean commitResponseFor(long expected,java.util.function.BooleanSupplier local) {
        synchronized(LOCK) { return generation()==expected && local.getAsBoolean(); }
    }
    public boolean canMeasure(long expectedGeneration){return read(s->s.optLong("gen",0)==expectedGeneration && allowed(s));}
    public boolean consent(){return read(s->s.optBoolean("consent",false));}
    public boolean paused(){return read(s->s.optBoolean("paused",true));}
    public boolean publicOptIn(){return read(s->s.optBoolean("public",false));}
    public boolean background(){return read(s->s.optBoolean("background",false));}
    public boolean deletePending(){return read(s->s.optBoolean("delete",false));}
    public boolean pausePending(){return read(s->s.optBoolean("pauseDirty",false));}
    public String origin(){return read(s->s.optString("origin",""));}
    public String token(){return read(s->s.optString("token",""));}
    public String region(){return read(s->s.optString("region",""));}
    public String operator(){return read(s->s.optString("operator",""));}
    public String netType(){return read(s->s.optString("net_type","fixed"));}

    public void setOrigin(String raw){
        String origin=RadarApi.normalizeOrigin(raw);
        write(s->{
            String old=s.optString("origin","");
            if (old.equals(origin)) return null;
            if (!s.optString("token","").isEmpty() || s.optBoolean("delete")) throw new IllegalArgumentException("Сначала отключи устройство");
            s.put("origin",origin); bump(s); return null;
        });
    }
    public void setProfile(String region,String operator,String netType){
        boundedText(region,120); boundedText(operator,120);
        if(!("fixed".equals(netType)||"mobile".equals(netType))) throw new IllegalArgumentException("Тип сети");
        write(s->{s.put("region",region); s.put("operator",operator); s.put("net_type",netType); return null;});
    }
    private static String checkedToken(String token){
        if(token==null || !token.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Некорректный токен устройства");
        return token;
    }
    public void saveToken(String value){saveTokenFor(origin(),value);}
    /** Register responses are bound to their originating HTTPS service even if a screen changes while in flight. */
    public void saveTokenFor(String origin,String value){
        final String expected=RadarApi.normalizeOrigin(origin), token=checkedToken(value);
        write(s->{
            if(!expected.equals(s.optString("origin","")) || !s.optBoolean("consent") || s.optBoolean("delete") || !s.optString("token","").isEmpty())
                throw new IllegalArgumentException("Состояние регистрации изменилось");
            s.put("token",token); stop(s); bump(s); return null;
        });
    }
    public void replaceToken(String value){replaceToken(token(),value);}
    public boolean replaceToken(String expected,String value){
        final String token=checkedToken(value);
        return write(s->{if(expected==null || expected.isEmpty() || !expected.equals(s.optString("token",""))) return false;
            s.put("token",token); bump(s); return true;});
    }
    public void setConsent(boolean enabled){
        write(s->{if(enabled && s.optBoolean("delete")) throw new IllegalArgumentException("Дождись удаления устройства");
            if(s.optBoolean("consent")==enabled)return null;
            s.put("consent",enabled);
            if(!enabled) minimizeForDeletion(s);
            bump(s); return null;
        });
    }
    public void setPublicOptIn(boolean enabled){
        write(s->{if(enabled && (!s.optBoolean("consent") || s.optBoolean("delete"))) throw new IllegalArgumentException("Требуется согласие");
            if(s.optBoolean("public")==enabled)return null;
            s.put("public",enabled); s.put("pauseDirty",true); if(!enabled){stop(s);s.put("background",false);}
            bump(s); return null;});
    }
    public void setBackground(boolean enabled){
        write(s->{if(enabled && (!s.optBoolean("consent") || s.optBoolean("delete"))) throw new IllegalArgumentException("Требуется согласие");
            if(s.optBoolean("background")==enabled)return null;
            s.put("background",enabled); bump(s); return null;});
    }
    private void latchStop(){
        PauseLatch.signal(app);
        try{PauseLatch.persist(app);}catch(Exception e){throw new StoreException(Failure.STORAGE_IO);}
    }
    public void setPaused(boolean paused){
        synchronized(LOCK){
            if(paused)latchStop();
            long stamp=PauseLatch.stamp(app);
            write(s->{
                if(!paused && (!s.optBoolean("public") || !s.optBoolean("consent") || s.optBoolean("delete") || s.optString("token","").isEmpty()))
                    throw new IllegalArgumentException("Сначала подключись и дай согласие");
                if(s.optBoolean("paused",true)==paused)return null;
                if(paused)stop(s); else{s.put("paused",false);s.put("pauseDirty",true);}
                bump(s); return null;
            });
            if(!paused)try{PauseLatch.release(app,stamp);}catch(Exception e){throw new StoreException(Failure.STORAGE_IO);}
        }
    }
    public void markPauseSynced(){markPauseSynced(paused());}
    public void markPauseSynced(boolean expected){write(s->{if(s.optBoolean("paused",true)==expected)s.put("pauseDirty",false);return null;});}
    public boolean markPauseSynced(long expectedGeneration){return write(s->{
        if(s.optLong("gen",0)!=expectedGeneration)return false;s.put("pauseDirty",false);return true;});}

    // Revocation must erase profile, history and buffered reports locally even if the server
    // never becomes reachable again. Keep only the credential binding needed for DELETE,
    // the stop flags and keyed rolling quota records; otherwise a re-enrollment could reset limits.
    private static void minimizeForDeletion(JSONObject s) throws Exception {
        boolean registered=!s.optString("token","").isEmpty();
        Set<String> keep=new HashSet<>(Arrays.asList("gen","events","salt"));
        if(registered){keep.add("token");keep.add("origin");}
        ArrayList<String> gone=new ArrayList<>();
        for(Iterator<String> it=s.keys();it.hasNext();){String k=it.next();if(!keep.contains(k))gone.add(k);}
        for(String k:gone)s.remove(k);
        s.put("delete",registered);s.put("consent",false);s.put("public",false);s.put("background",false);stop(s);
    }
    public void requestDelete(){
        synchronized(LOCK){
            latchStop();
            write(s->{minimizeForDeletion(s);bump(s);return null;});
        }
    }
    /** Drop all personally identifying data; preserve anonymous 24h budget to prevent cycling registration. */
    public void clearDevice(){
        write(s->{
            Set<String> keep=new HashSet<>(Arrays.asList("gen","events","salt"));
            ArrayList<String> gone=new ArrayList<>();
            for(Iterator<String> it=s.keys();it.hasNext();){String name=it.next();if(!keep.contains(name))gone.add(name);}
            for(String k:gone)s.remove(k);
            bump(s);return null;
        });
    }
    public boolean wifiAllowed(){return read(s->s.optBoolean("wifi",true));}
    public boolean mobileAllowed(){return read(s->s.optBoolean("mobile",false));}
    public boolean wifiOnly(){return !mobileAllowed() && wifiAllowed();}
    public boolean chargingOnly(){return read(s->s.optBoolean("charging",false));}
    public int minBattery(){return read(s->s.optInt("battery",20));}
    public int dailyMiB(){return read(s->s.optInt("daily",10));}
    public void setNetworkPolicy(boolean wifiOnly,boolean chargingOnly,int minBattery,int dailyMiB){
        setNetworkPolicy(true,!wifiOnly,chargingOnly,minBattery,dailyMiB);
    }
    public void setNetworkPolicy(boolean wifi,boolean mobile,boolean charging,int minBattery,int dailyMiB){
        if(minBattery<0 || minBattery>100 || dailyMiB<1 || dailyMiB>1024)throw new IllegalArgumentException("Ограничения вне диапазона");
        write(s->{s.put("wifi",wifi);s.put("mobile",mobile);s.put("charging",charging);s.put("battery",minBattery);s.put("daily",dailyMiB);
            bump(s);return null;});
    }

    /** Validate every saved event rather than treating a bad record as available quota. */
    private static JSONArray recent(JSONObject s,long now) throws Exception {
        if(now<=0)throw new IllegalArgumentException("Некорректные часы");
        JSONArray rows=s.has("events")?s.getJSONArray("events"):new JSONArray(), kept=new JSONArray();
        if(rows.length()>MAX_EVENTS)throw new IOException();
        for(int i=0;i<rows.length();i++){
            JSONObject e=rows.getJSONObject(i);long at=e.getLong("at"), bytes=e.getLong("bytes");
            if(at<=0 || bytes<=0 || bytes>1024*MIB || !e.getString("host").matches("[a-f0-9]{64}")
               || !e.getString("ticket").matches("[a-f0-9]{32}") || !e.getString("lease").matches("[a-f0-9]{64}")
               || (e.has("ip") && !e.getString("ip").matches("[a-f0-9]{64}")))throw new IOException();
            // A backwards wall clock never frees quota early.
            if(at>now || now-at<DAY)kept.put(e);
        }
        return kept;
    }
    private static long usage(JSONArray rows) throws Exception {
        long bytes=0;for(int i=0;i<rows.length();i++)bytes+=rows.getJSONObject(i).getLong("bytes");return bytes;
    }
    public long usedBytes(long nowMs){return read(s->usage(recent(s,nowMs)));}
    public int attempts24h(long nowMs){return read(s->recent(s,nowMs).length());}
    private static String digest(JSONObject s,String input) throws Exception {
        String key=s.optString("salt","");
        if(key.isEmpty()){
            if(s.has("events") && s.getJSONArray("events").length()>0)throw new IOException();
            key=Base64.encodeToString(random(32),Base64.NO_WRAP);s.put("salt",key);
        }
        byte[] salt=Base64.decode(key,Base64.NO_WRAP);
        if(salt.length!=32)throw new IOException();
        Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(salt,"HmacSHA256"));
        return hex(m.doFinal(input.getBytes(StandardCharsets.US_ASCII)));
    }
    private static boolean hostname(String s){
        if(s==null || s.length()>253 || !s.equals(s.toLowerCase(Locale.ROOT))||s.indexOf('.')<0)return false;
        for(String label:s.split("\\.",-1))
            if(!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))return false;
        return true;
    }
    /** Physical attempt is charged before any DNS/TXT/HTTP. Lease IDs are 64 hex; no raw host/IP saved in the ledger. */
    public String reserveHost(String host,String leaseId,long estimatedBytes,long nowMs){
        if(!hostname(host) || leaseId==null || !leaseId.matches("[0-9a-f]{64}") || estimatedBytes<=0 || estimatedBytes>1024*MIB)return "";
        return write(s->{
            if(!allowed(s))return "";
            JSONArray rows=recent(s,nowMs);
            long limit=(long)s.optInt("daily",10)*MIB;
            if(rows.length()>=MAX_EVENTS || usage(rows)>limit-estimatedBytes)return "";
            String h=digest(s,"host:"+host),l=digest(s,"lease:"+leaseId);
            for(int i=0;i<rows.length();i++){
                JSONObject e=rows.getJSONObject(i);long at=e.getLong("at");
                if(at>nowMs || l.equals(e.getString("lease")) || (nowMs-at<HOUR&&h.equals(e.getString("host"))))return "";
            }
            String id=hexRandom(16);
            rows.put(new JSONObject().put("at",nowMs).put("bytes",estimatedBytes).put("host",h).put("lease",l).put("ticket",id));
            s.put("events",rows);
            return id;
        });
    }
    private static String numericIp(String ip){
        // Restrict alphabet before parsing so this method never invokes network DNS.
        if(ip==null || ip.isEmpty() || ip.length()>45)return null;
        if(ip.contains(":")){
            if(!ip.matches("[a-fA-F0-9:.]+"))return null;
        }else{
            String[] b=ip.split("\\.",-1);
            if(b.length!=4)return null;
            for(String part:b){if(!part.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(part)>255)return null;}
        }
        try { return hex(InetAddress.getByName(ip).getAddress()); } catch(Exception e){return null;}
    }
    public boolean bindIp(String ticket,String numericIp,long nowMs) {
        if(ticket==null || !ticket.matches("[a-f0-9]{32}"))return false;
        final String canonical=numericIp(numericIp);
        if(canonical==null)return false;
        return write(s->{
            if(!allowed(s))return false;
            JSONArray rows=recent(s,nowMs);String hash=digest(s,"ip:"+canonical);JSONObject own=null;
            for(int i=0;i<rows.length();i++){
                JSONObject e=rows.getJSONObject(i);long at=e.getLong("at");
                if(at>nowMs || (nowMs-at<HOUR && hash.equals(e.optString("ip",""))))return false;
                if (e.getString("ticket").equals(ticket))own=e;
            }
            if(own==null || own.has("ip") || nowMs-own.getLong("at")>=60_000)return false;
            own.put("ip",hash);s.put("events",rows);return true;
        });
    }
    /** Convenience for callers who already have a validated address, not for resolving DNS. */
    public boolean reserveAttempt(String host,String ip,long estimatedBytes,long nowMs){
        String ticket=reserveHost(host,hexRandom(32),estimatedBytes,nowMs);
        return !ticket.isEmpty() && bindIp(ticket,ip,nowMs);
    }

    public String pendingResult(){return read(s->s.optString("pending",""));}
    public long pendingUntil(){return read(s->s.optLong("until",0));}
    public String pendingHost(){return read(s->s.optString("pendingHost",""));}
    public String pendingKind(){return read(s->s.optString("pendingKind",""));}
    public long pendingAt(){return read(s->s.optLong("pendingAt",0));}
    public boolean setPendingResult(String exact,long leaseUntil,long expectedGen,String host,String kind,long measurementAt){
        if(exact==null || exact.isEmpty() || exact.length()>16384 || leaseUntil<=0 || measurementAt<=0
           || !(host.isEmpty() || hostname(host)) || !(kind.isEmpty() || kind.matches("dns|tls|http|https")))
           throw new IllegalArgumentException("Некорректный результат");
        return write(s->{
            if(expectedGen!=s.optLong("gen",0) || !allowed(s))return false;
            JSONObject payload=new JSONObject(exact);
            if(payload.getLong("check_id")<=0 || !payload.getString("lease_id").matches("[a-f0-9]{64}")
               || !(payload.get("ok") instanceof Boolean))throw new IllegalArgumentException("Некорректный результат");
            String old=s.optString("pending","");
            if(!old.isEmpty())return old.equals(exact); // Never overwrite an unacknowledged result with a different lease.
            s.put("pending",exact);s.put("until",leaseUntil);s.put("pendingHost",host);s.put("pendingKind",kind);s.put("pendingAt",measurementAt);
            return true;
        });
    }
    public boolean setPendingResult(String exact,long leaseUntil,long gen,String host,String kind){
        return setPendingResult(exact,leaseUntil,gen,host,kind,System.currentTimeMillis());
    }
    public boolean setPendingResult(String exact,long leaseUntil,long gen){
        return setPendingResult(exact,leaseUntil,gen,"","");
    }
    public void setPendingResult(String exact,long leaseUntil){
        if(!setPendingResult(exact,leaseUntil,generation()))throw new IllegalStateException("Результат не сохранён");
    }
    /** The caller should always provide the lease expiry; this fallback immediately expires rather than sending stale data. */
    public void setPendingResult(String exact){setPendingResult(exact,System.currentTimeMillis());}
    public void clearPendingResult(){write(s->{clearPending(s);return null;});}
    public boolean clearPendingResult(String exact,long expectedGen){return write(s->{
        if(expectedGen!=s.optLong("gen",0) || !s.optString("pending","").equals(exact))return false;
        clearPending(s);return true;});}
    public JSONArray history(){return read(s->{JSONArray a=s.optJSONArray("history");return a!=null?a:new JSONArray();});}
    private static void addHistory(JSONObject s,String host,String kind,boolean ok,long latencyMs,long at) throws Exception{
        if(!hostname(host) || kind==null || !kind.matches("dns|tls|http|https") || at<=0 || latencyMs<0 || latencyMs>600_000)return;
        JSONArray out=new JSONArray();
        out.put(new JSONObject().put("at_ms",at).put("kind",kind).put("host",host).put("ok",ok).put("latency_ms",latencyMs));
        JSONArray old=s.optJSONArray("history");
        if(old!=null) for(int i=0;i<old.length()&&out.length()<MAX_HISTORY;i++)out.put(old.getJSONObject(i));
        s.put("history",out);
    }
    public void addHistory(String host,String kind,boolean ok,long latencyMs,long at){
        write(s->{if(allowed(s))addHistory(s,host,kind,ok,latencyMs,at);return null;});
    }
    /** Only the ACK of the exact pending bytes may add a history row. The clear + append is atomic. */
    public boolean finishPendingResult(String expectedExact,long expectedGeneration){
        return write(s->{
            if(!allowed(s) || s.optLong("gen",0)!=expectedGeneration || expectedExact==null || expectedExact.isEmpty() ||
               !expectedExact.equals(s.optString("pending","")))return false;
            JSONObject p=new JSONObject(expectedExact);
            addHistory(s,s.optString("pendingHost",""),s.optString("pendingKind",""),p.getBoolean("ok"),p.optLong("latency_ms",0),s.optLong("pendingAt",0));
            clearPending(s);return true;
        });
    }
}
