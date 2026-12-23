package com.lizercool.radar;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import android.net.Network;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.CookieHandler;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Device-only, single-origin transport. No owner/admin endpoints, WebView, shared cookies or logging. */
public final class RadarApi {
    private static final String PREFIX = "/api/v1/nodes/";
    private static final int MAX_BODY = 65536, MAX_SEND = 4096;
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern TOKEN = Pattern.compile("[a-f0-9]{64}");
    private static final ScheduledThreadPoolExecutor DEADLINES = deadlines();
    private final String origin, token;
    private final Factory factory;
    private final Set<HttpsURLConnection> active = new HashSet<>();
    private volatile boolean stopped;

    private static ScheduledThreadPoolExecutor deadlines() {
        ScheduledThreadPoolExecutor e = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "radar-api-deadline");
            t.setDaemon(true); return t;
        });
        e.setRemoveOnCancelPolicy(true); return e;
    }

    interface Factory { HttpsURLConnection open(URL url) throws IOException; }

    /** Supply null or empty token ONLY before registration. Do not carry a token when changing the origin. */
    public RadarApi(String httpsOrigin, String deviceToken) {
        this(httpsOrigin, deviceToken, (Network)null);
    }
    /** Bind the API control traffic to the same physical network as this measurement cycle. */
    public RadarApi(String httpsOrigin, String deviceToken, Network network) {
        this(httpsOrigin, deviceToken, u -> (HttpsURLConnection)(network == null ? u.openConnection(Proxy.NO_PROXY) : network.openConnection(u, Proxy.NO_PROXY)));
    }
    RadarApi(String httpsOrigin, String deviceToken, Factory factory) {
        origin = normalizeOrigin(httpsOrigin);
        if (deviceToken != null && !deviceToken.isEmpty() && !TOKEN.matcher(deviceToken).matches())
            throw new IllegalArgumentException("Invalid device token");
        this.token = deviceToken == null || deviceToken.isEmpty() ? null : deviceToken;
        this.factory = factory;
    }

    /** A canonical HTTPS DNS origin: optional port, no path, credentials, fragments or query. */
    public static String normalizeOrigin(String input) {
        final String err = "Enter an HTTPS origin, for example https://radar.example.org";
        if (input == null || input.isEmpty() || input.length() > 320) throw new IllegalArgumentException(err);
        try {
            URI u = new URI(input);
            String h = u.getHost();
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.isOpaque() || h == null ||
                u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null ||
                !(u.getRawPath().isEmpty() || u.getRawPath().equals("/"))) throw new IllegalArgumentException(err);
            h = h.toLowerCase(Locale.ROOT);
            String[] labels = h.split("\\.", -1);
            if (labels.length < 2 || h.length() > 253 || !labels[labels.length-1].matches("[a-z][a-z0-9-]*")) throw new IllegalArgumentException(err);
            for (String l : labels) if (!LABEL.matcher(l).matches()) throw new IllegalArgumentException(err);
            int p = u.getPort();
            if (p == 0 || p > 65535 || !u.getRawAuthority().equalsIgnoreCase(h + (p == -1 ? "" : ":" + p)))
                throw new IllegalArgumentException(err);
            return "https://" + h + ((p == -1 || p == 443) ? "" : ":" + p);
        } catch (URISyntaxException e) { throw new IllegalArgumentException(err); }
    }

    public static final class ApiException extends IOException {
        public final int status;
        /** -1 if absent/invalid, otherwise seconds bounded to one day. */
        public final long retryAfterSeconds;
        ApiException(int code, long retry) { super("Radar API HTTP " + code); status = code; retryAfterSeconds = retry; }
    }

    public JSONObject register(String invite, String region, String operator, String netType) throws IOException {
        if (token != null) throw new IOException("Device is already registered");
        if (invite == null || invite.isEmpty() || invite.length() > 256 ||
                !deviceLabel(region) || !deviceLabel(operator) || !("mobile".equals(netType) || "fixed".equals(netType)))
            throw new IOException("Invalid enrollment fields");
        JSONObject r = call("POST","register",false, json("invite",invite,"region",region.trim(),"operator",operator.trim(),"net_type",netType),201);
        if (!isToken(r.opt("token")) || !Boolean.FALSE.equals(r.opt("approved"))) throw bad();
        return r;
    }
    private static boolean deviceLabel(String v) {
        if (v == null || v.trim().isEmpty() || v.trim().getBytes(StandardCharsets.UTF_8).length > 100) return false;
        for (int i=0;i<v.length();) {
            int cp = v.codePointAt(i); i += Character.charCount(cp);
            if (Character.isISOControl(cp) || cp == 0xfffd || Character.getType(cp) == Character.FORMAT || Character.getType(cp) == Character.SURROGATE) return false;
        } return true;
    }
    public JSONObject me() throws IOException {
        JSONObject r = call("GET","me",true,null,200);
        if (integer(r,"id") <= 0 || !(r.opt("approved") instanceof Boolean) || !(r.opt("paused") instanceof Boolean) ||
            !(r.opt("blocked") instanceof Boolean) || !(r.opt("public_web_opt_in") instanceof Boolean) ||
            !(r.opt("region") instanceof String) || !(r.opt("operator") instanceof String) ||
            !("fixed".equals(r.opt("net_type")) || "mobile".equals(r.opt("net_type")))) throw bad();
        return r;
    }
    public JSONObject config() throws IOException {
        JSONObject r = call("GET","config",true,null,200);
        if (integer(r,"poll_seconds") < 1 || integer(r,"timeout_ms") < 1) throw bad();
        return r;
    }
    public JSONObject stats() throws IOException {
        JSONObject r = call("GET","stats",true,null,200);
        if (integer(r,"completed") < 0) throw bad(); return r;
    }
    public void heartbeat() throws IOException {
        if (!Boolean.TRUE.equals(call("POST","heartbeat",true,"{}",200).opt("ok"))) throw bad();
    }
    public JSONObject tasks() throws IOException {
        JSONObject r = call("GET","tasks?capabilities=v4&public_web=1",true,null,200);
        JSONArray t = r.optJSONArray("tasks");
        if (t == null || t.length() > 5) throw bad();
        // Validation of each lease, pinned IPs and consent is still REQUIRED before a measurement.
        return r;
    }
    public void patchMe(Boolean paused, Boolean publicWebOptIn) throws IOException {
        if (paused == null && publicWebOptIn == null) throw new IOException("Missing device state");
        call("PATCH","me",true,json("paused",paused,"public_web_opt_in",publicWebOptIn),204);
    }
    public void deleteMe() throws IOException { call("DELETE","me",true,null,204); }
    public JSONObject refresh() throws IOException {
        JSONObject r = call("POST","refresh",true,"{}",200);
        if (!isToken(r.opt("token"))) throw bad(); return r;
    }
    /** Send persisted representation verbatim; never generate a different report after a lost ACK. */
    public void postResult(String exactJson) throws IOException {
        if (exactJson == null || exactJson.length() > MAX_SEND || exactJson.isEmpty()) throw new IOException("Invalid stored result");
        validateReport(exactJson);
        if (!Boolean.TRUE.equals(call("POST","results",true,exactJson,200).opt("accepted"))) throw bad();
    }
    /** Validate, but do not reserialize: a retry sends exactly the original UTF-8 report.
     * No hostname, IP, headers or unrecognized metric may leave this transport. */
    static void validateReport(String exactJson) throws IOException {
        byte[] bytes=exactJson.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_SEND) throw bad();
        try {
            JSONObject r=parseBody(bytes);
            for(java.util.Iterator<String> it=r.keys();it.hasNext();) {
                switch(it.next()) {
                    case "check_id":case "lease_id":case "ok":case "latency_ms":case "metrics":break;
                    default:throw bad();
                }
            }
            if(integer(r,"check_id")<=0 || !isToken(r.opt("lease_id")) || !(r.opt("ok") instanceof Boolean)) throw bad();
            bounded(r,"latency_ms",0,30000);
            if(!r.has("metrics"))return;
            JSONObject m=r.optJSONObject("metrics"); if(m==null)throw bad();
            for(java.util.Iterator<String> it=m.keys();it.hasNext();) {
                String k=it.next();
                switch(k) {
                    case "dns_ms":case "connect_ms":case "tls_ms":case "http_ms":bounded(m,k,0,30000);break;
                    case "http_status":bounded(m,k,100,599);break;
                    case "tls_days_left":bounded(m,k,-36600,36600);break;
                    case "tls_version":if(!("1.2".equals(m.opt(k))||"1.3".equals(m.opt(k))))throw bad();break;
                    case "error_code":
                        Object e=m.opt(k); if(!(e instanceof String)||!((String)e).matches("(dns|connect|tls|http)_(timeout|failed)|tls_certificate|http_status"))throw bad();
                        break;
                    default:throw bad();
                }
            }
        } catch(JSONException e){throw bad();}
    }
    private static void bounded(JSONObject o,String k,long lo,long hi) throws IOException {
        long n=integer(o,k); if(n<lo||n>hi)throw bad();
    }
    /** One-way; make a fresh instance for a new, explicitly authorized control/worker operation. */
    public void cancel() {
        HttpsURLConnection[] copy;
        synchronized(active) { stopped=true; copy=active.toArray(new HttpsURLConnection[0]); }
        for (HttpsURLConnection c:copy) c.disconnect();
    }
    private void check() throws IOException {
        if (stopped || Thread.currentThread().isInterrupted()) throw new IOException("Radar API cancelled");
    }
    private static boolean isToken(Object o) { return o instanceof String && TOKEN.matcher((String)o).matches(); }
    private static long integer(JSONObject o,String k) throws IOException {
        Object n=o.opt(k);
        if (!(n instanceof Integer || n instanceof Long)) throw bad();
        return ((Number)n).longValue();
    }
    private static IOException bad() { return new IOException("Invalid Radar API response"); }
    private static String json(Object... keys) throws IOException {
        try {
            JSONObject o = new JSONObject();
            for (int i=0; i<keys.length; i+=2) if (keys[i+1] != null) o.put((String)keys[i],keys[i+1]);
            return o.toString();
        } catch (JSONException e) { throw new IOException("Invalid device request"); }
    }
    static long retrySeconds(String h, Instant now) {
        if (h == null || h.length()>64) return -1;
        try {
            if (h.matches("[0-9]{1,18}")) return Math.min(86400,Long.parseLong(h));
            return Math.min(86400,Math.max(0, Duration.between(now,ZonedDateTime.parse(h,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds()));
        } catch (RuntimeException ignored) { return -1; }
    }
    private JSONObject call(String method,String path,boolean auth,String input,int expect) throws IOException {
        check();
        if (auth && token == null) throw new IOException("Device is not registered");
        // This process deliberately does not install a shared cookie jar; refuse if one appears.
        if (CookieHandler.getDefault() != null) throw new IOException("Shared HTTP cookies are not permitted");
        byte[] data = input == null ? null : input.getBytes(StandardCharsets.UTF_8);
        if (data != null && data.length > MAX_SEND) throw new IOException("Device request too large");
        HttpsURLConnection c = factory.open(new URL(origin + PREFIX + path));
        synchronized(active) {
            if (stopped) { c.disconnect(); throw new IOException("Radar API cancelled"); }
            active.add(c);
        }
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        ScheduledFuture<?> timer = DEADLINES.schedule(c::disconnect,15,TimeUnit.SECONDS);
        try {
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setAllowUserInteraction(false);
            c.setConnectTimeout(6000); c.setReadTimeout(6000);
            c.setRequestMethod(method);
            c.setRequestProperty("User-Agent","LizerCool-Radar-Android/1");
            c.setRequestProperty("Accept","application/json");
            c.setRequestProperty("Accept-Encoding","identity");
            c.setRequestProperty("Cache-Control","no-store");
            if (auth) c.setRequestProperty("Authorization","Bearer " + token);
            if (data != null) {
                c.setDoOutput(true); c.setFixedLengthStreamingMode(data.length);
                c.setRequestProperty("Content-Type","application/json; charset=utf-8");
                check();
                try (OutputStream os=c.getOutputStream()) { check(); os.write(data); }
            }
            check();
            int status=c.getResponseCode();
            check();
            if (status != expect) throw new ApiException(status, retrySeconds(c.getHeaderField("Retry-After"), Instant.now()));
            if (expect==204) return new JSONObject();
            String type=c.getContentType(), encoding=c.getContentEncoding();
            if (type==null || !type.split(";",2)[0].trim().equalsIgnoreCase("application/json") ||
                (encoding != null && !encoding.equalsIgnoreCase("identity")) || c.getContentLengthLong()>MAX_BODY) throw bad();
            try (InputStream is=c.getInputStream(); ByteArrayOutputStream dst=new ByteArrayOutputStream()) {
                byte[] chunk=new byte[2048]; int n;
                while ((n=is.read(chunk))!=-1) {
                    check();
                    if (System.nanoTime()-until>=0 || (dst.size()+n)>MAX_BODY) throw bad();
                    dst.write(chunk,0,n);
                }
                check();
                if (System.nanoTime()-until>=0) throw bad();
                return parseBody(dst.toByteArray());
            }
        } catch (ApiException ex) { throw ex;
        } catch (IOException | JSONException | RuntimeException ignored) {
            // Transport/JSON exceptions can echo the origin, fields, tokens or untrusted response bytes.
            throw new IOException(stopped ? "Radar API cancelled" : "Radar API response or connection failed");
        } finally {
            timer.cancel(false);
            synchronized(active) { active.remove(c); }
            c.disconnect();
        }
    }

    // The stock JSONObject(String) is lenient, including silently accepting duplicate keys.
    // Validate with a bounded streaming parser *before* handing any server-supplied task to the runner.
    static JSONObject parseBody(byte[] data) throws IOException, JSONException {
        if (data.length > MAX_BODY) throw bad();
        final String s;
        try { s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString(); }
        catch (CharacterCodingException e) { throw bad(); }
        try (JsonReader reader=new JsonReader(new StringReader(s))) {
            reader.setLenient(false);
            Object result=readValue(reader, 0);
            if (!(result instanceof JSONObject) || reader.peek() != JsonToken.END_DOCUMENT) throw bad();
            return (JSONObject)result;
        }
    }
    private static Object readValue(JsonReader reader, int depth) throws IOException, JSONException {
        if (depth > 16) throw bad();
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                reader.beginObject();
                JSONObject object=new JSONObject();
                while(reader.hasNext()) {
                    String key=reader.nextName();
                    if (key.length()>128 || object.has(key) || object.length()>=128) throw bad();
                    object.put(key, readValue(reader,depth+1));
                }
                reader.endObject(); return object;
            case BEGIN_ARRAY:
                reader.beginArray();
                JSONArray array=new JSONArray();
                while(reader.hasNext()) {
                    if (array.length()>=128) throw bad();
                    array.put(readValue(reader,depth+1));
                }
                reader.endArray(); return array;
            case BOOLEAN: return reader.nextBoolean();
            case NULL: reader.nextNull(); return JSONObject.NULL;
            case STRING:
                String str=reader.nextString();
                if (str.length()>1024) throw bad();
                return str;
            case NUMBER:
                String n=reader.nextString();
                if (n.length()>20 || !n.matches("-?(0|[1-9][0-9]*)")) throw bad();
                try { return Long.parseLong(n); } catch (NumberFormatException ex) { throw bad(); }
            default: throw bad();
        }
    }
}
