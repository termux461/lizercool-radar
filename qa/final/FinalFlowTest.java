package com.lizercool.radar;

import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

/** Off-device compatibility checks across wire decoding, task admission and report encoding. No DNS or sockets. */
public final class FinalFlowTest {
  private static int assertions;
  static void ok(boolean b){assertions++;if(!b)throw new AssertionError("check "+assertions);}
  interface Step{void run() throws Exception;}
  static void denied(Step s) throws Exception {boolean refused=false;try{s.run();}catch(IllegalArgumentException|java.io.IOException ex){refused=true;}ok(refused);}
  public static void main(String[] args)throws Exception{
    long now=Instant.parse("2026-12-23T12:34:00Z").toEpochMilli();
    String lease="a".repeat(64);
    String payload="{\"tasks\":[{\"check_id\":17,\"catalog_target_id\":3,\"lease_id\":\""+lease+"\",\"lease_until\":\"2026-12-23T12:36:00Z\",\"kind\":\"https\",\"port\":443,\"metrics_version\":1,\"scope\":\"public_web\",\"public_web\":true,\"host\":\"lab.example.org\",\"public_ips\":[\"93.184.215.14\"]}]}";
    JSONObject wire = RadarApi.parseBody(payload.getBytes(StandardCharsets.UTF_8));
    JSONObject j=wire.getJSONArray("tasks").getJSONObject(0);
    PublicTask t=PublicTask.parse(j,now);
    ok(t.checkId==17 && t.catalogTargetId==3 && t.leaseId.equals(lease));
    InetAddress pinned=InetAddress.getByAddress(new byte[]{93,(byte)184,(byte)215,14});
    InetAddress privateIp=InetAddress.getByAddress(new byte[]{10,1,2,3});
    InetAddress other=InetAddress.getByAddress(new byte[]{93,(byte)184,(byte)215,15});
    ok(pinned.equals(Probe.choose(t,List.of(pinned))));ok(Probe.choose(t,List.of(other))==null);ok(Probe.choose(t,List.of(pinned,privateIp))==null);
    String req=new String(Probe.head(t.host),StandardCharsets.US_ASCII);
    ok(req.startsWith("HEAD / HTTP/1.1\r\nHost: lab.example.org\r\n"));ok(!req.contains("Authorization")&&!req.contains(lease));
    int[] outcomes={200,302,451,503};
    for(int code:outcomes){
      int got=Probe.readHead(new ByteArrayInputStream(("HTTP/1.1 "+code+" Fixture\r\nLocation: https://lab.example.org/ignored\r\n\r\n").getBytes(StandardCharsets.US_ASCII)));
      ok(got==code);
      JSONObject m=new JSONObject().put("http_status",got);
      if(got>=400)m.put("error_code","http_status");
      String report=new JSONObject().put("check_id",t.checkId).put("lease_id",t.leaseId).put("ok",got<400).put("latency_ms",12).put("metrics",m).toString();
      RadarApi.validateReport(report);ok(!report.contains(t.host)&&!report.contains("Location")); // same string is available for retry
    }
    denied(()->PublicTask.parse(j,now+120000));
    denied(()->PublicTask.parse(new JSONObject(j.toString()).put("scope","private"),now));
    denied(()->PublicTask.parse(new JSONObject(j.toString()).put("path","/test"),now));
    denied(()->RadarApi.parseBody("{\"tasks\":[],\"tasks\":[]}".getBytes(StandardCharsets.UTF_8)));
    System.out.println("PASS "+assertions+" offline checks across API, v4 task and probe/report boundaries; no physical device or network measurements");
  }
}
