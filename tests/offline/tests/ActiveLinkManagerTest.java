import com.c11.cartool.link.*;
import java.util.*;
public class ActiveLinkManagerTest {
  static int fails=0;
  static void check(boolean ok,String msg){ System.out.println((ok?"PASS ":"FAIL ")+msg); if(!ok) fails++; }
  static Map<String,Object> obj(String s){ return MiniJson.parseObject(s); }
  static List<String> drain(ActiveLinkManager.StreamHandle h,long ms) throws Exception {
    List<String> out=new ArrayList<>(); long end=System.currentTimeMillis()+ms;
    while(System.currentTimeMillis()<end){ long rem=end-System.currentTimeMillis(); String m=h.poll(rem>0?rem:1); if(m==null) break; if(ActiveLinkManager.CLOSE_SENTINEL.equals(m)){ out.add("<CLOSE>"); break;} out.add(m); }
    return out;
  }
  static String waitType(ActiveLinkManager.StreamHandle h,String type,long ms) throws Exception {
    long end=System.currentTimeMillis()+ms;
    while(System.currentTimeMillis()<end){ String m=h.poll(50); if(m==null) continue; if(ActiveLinkManager.CLOSE_SENTINEL.equals(m)) return "<CLOSE>"; if(m.contains("\"type\":\""+type+"\"")) return m; }
    return null;
  }
  public static void main(String[] a) throws Exception {
    ActiveLinkManager mgr=new ActiveLinkManager(1500,500,500,300,2,50);
    String body="{\"token\":\"t\",\"protocol\":\"c11-link/1\",\"appId\":\"com.example.cam\",\"package\":\"com.example.cam\",\"name\":\"Cam\",\"version\":\"1.0\",\"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"},{\"topic\":\"signal.fault.*\",\"mode\":\"edge\"},{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":10,\"fields\":[\"speed\",\"gear\",\"motorVoltage\"]}],\"callbacks\":[{\"method\":\"openCamera\",\"when\":\"signal.turn\"},{\"method\":\"showFault\",\"when\":\"signal.fault.*\"}]}";
    String r=mgr.register(body,"tok"); Map<String,Object> ro=obj(r);
    check(Boolean.TRUE.equals(ro.get("success")),"register success");
    check(Long.valueOf(1500L).equals(ro.get("leaseTtlMs")),"ttl=1500");
    String cid=(String)ro.get("clientId"), st=(String)ro.get("sessionToken");
    check(cid!=null && st!=null && ((String)ro.get("streamUrl")).contains("clientId="+cid),"ids+streamUrl");
    ActiveLinkManager.StreamHandle h=mgr.attachStream(cid,st); check(h!=null,"attach stream");
    String hello=waitType(h,"hello",500); check(hello!=null && hello.contains("c11-link/1"),"hello frame");
    mgr.publishSignal("signal.turn","left");
    String ev=waitType(h,"event",500); check(ev!=null && ev.contains("\"topic\":\"signal.turn\"") && ev.contains("\"value\":\"left\""),"event turn");
    String inv=waitType(h,"invoke",500); check(inv!=null && inv.contains("\"method\":\"openCamera\""),"invoke openCamera");
    mgr.publishSignal("signal.fault.esp","1");
    String ev2=waitType(h,"event",500); check(ev2!=null && ev2.contains("signal.fault.esp"),"wildcard event signal.fault.*");
    String inv2=waitType(h,"invoke",500); check(inv2!=null && inv2.contains("showFault"),"wildcard invoke showFault");
    mgr.updateTelemetry(new HashMap<String,Object>(){{put("speed",42);put("gear","D");put("motorVoltage",12.3);put("regenPower",-5);put("other","x");}});
    String tel=waitType(h,"telemetry",500); check(tel!=null && tel.contains("\"speed\":42") && tel.contains("\"motorVoltage\":12.3") && !tel.contains("regenPower") && !tel.contains("other"),"telemetry fields filtered: "+tel);
    // renew via same register endpoint with ids
    String renew="{\"token\":\"t\",\"appId\":\"com.example.cam\",\"clientId\":\""+cid+"\",\"sessionToken\":\""+st+"\",\"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"}]}";
    // wait for lease_expiring from first lease (~remaining<=500)
    String exp=waitType(h,"lease_expiring",1300); check(exp!=null && exp.contains("remainingMs"),"lease_expiring before expiry: "+exp);
    Map<String,Object> rr=obj(mgr.register(renew,"tok")); check(Boolean.TRUE.equals(rr.get("success")),"renew success"); long oldExp=((Number)ro.get("expiresAt")).longValue(); long newExp=((Number)rr.get("expiresAt")).longValue(); check(newExp>oldExp,"renew extends expiresAt");
    // after renew, no subscription for fault.* anymore; publish fault should not produce event; turn still works
    mgr.publishSignal("signal.fault.esp","1"); Thread.sleep(150);
    // let expire without further renew (renew TTL=1500, warn=500)
    String exp2=waitType(h,"lease_expiring",2000); check(exp2!=null,"second lease expiring");
    String expd=waitType(h,"lease_expired",700); check(expd!=null,"lease_expired after TTL");
    String close=h.poll(500); check(ActiveLinkManager.CLOSE_SENTINEL.equals(close),"close sentinel after expired");
    Thread.sleep(150);
    check(obj(mgr.statusJson()).get("clients").equals(0) || ((Number)obj(mgr.statusJson()).get("clients")).intValue()==0,"session removed after expiry");
    // max clients / same app replacement
    ActiveLinkManager m2=new ActiveLinkManager(5000,1000,1000,500,2,50);
    Map<String,Object> b1=obj(m2.register("{\"appId\":\"app.b\",\"subscriptions\":[]}","t")); check(Boolean.TRUE.equals(b1.get("success")),"m2 register b");
    ActiveLinkManager.StreamHandle hb=m2.attachStream((String)b1.get("clientId"),(String)b1.get("sessionToken")); check(hb!=null,"m2 attach b");
    Map<String,Object> c1=obj(m2.register("{\"appId\":\"app.c\",\"subscriptions\":[]}","t")); check(Boolean.TRUE.equals(c1.get("success")),"m2 register c");
    Map<String,Object> d1=obj(m2.register("{\"appId\":\"app.d\",\"subscriptions\":[]}","t")); check(Boolean.FALSE.equals(d1.get("success")) && ((Number)d1.get("code")).intValue()==429,"m2 max clients reject d");
    Map<String,Object> b2=obj(m2.register("{\"appId\":\"app.b\",\"subscriptions\":[]}","t")); check(Boolean.TRUE.equals(b2.get("success")),"m2 re-register b replaces old");
    check(!((String)b2.get("clientId")).equals((String)b1.get("clientId")),"m2 new client id");
    String oldMsg=null; for(int k=0;k<6;k++){ oldMsg=hb.poll(200); if(oldMsg==null||ActiveLinkManager.CLOSE_SENTINEL.equals(oldMsg)) break; } check(ActiveLinkManager.CLOSE_SENTINEL.equals(oldMsg)||(oldMsg!=null && oldMsg.contains("lease_expired")),"old stream closed on replacement: "+oldMsg);
    // disconnect grace
    ActiveLinkManager m3=new ActiveLinkManager(5000,1000,1000,300,2,50);
    Map<String,Object> e1=obj(m3.register("{\"appId\":\"app.e\",\"subscriptions\":[]}","t"));
    ActiveLinkManager.StreamHandle he=m3.attachStream((String)e1.get("clientId"),(String)e1.get("sessionToken")); he.detach();
    Thread.sleep(600);
    check(((Number)obj(m3.statusJson()).get("clients")).intValue()==0,"disconnect grace removes session");
    // invalid session / token errors
    check(mgr.attachStream("bad","bad")==null,"invalid attach rejected");
    check(Boolean.FALSE.equals(obj(mgr.register("{\"appId\":\"x\",\"subscriptions\":[{\"topic\":\"bad topic!\",\"mode\":\"edge\"}]}","t")).get("success")),"invalid topic rejected");
    check(Boolean.FALSE.equals(obj(mgr.register("not-json","t")).get("success")),"invalid json rejected");
    System.out.println(fails==0?"ALL TESTS PASSED":("FAILURES="+fails));
    mgr.shutdown(); m2.shutdown(); m3.shutdown();
    if(fails!=0) System.exit(1);
  }
}