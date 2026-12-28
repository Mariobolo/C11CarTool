import com.c11.cartool.link.*; import java.util.*; import java.util.concurrent.*; import java.util.concurrent.atomic.*;
public class HighRateTest {
  static int fails=0; static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m);if(!ok)fails++;}
  public static void main(String[] a) throws Exception {
    ActiveLinkManager m=new ActiveLinkManager(10000,1000,2000,500,4,200);
    Map<String,Object> pre=MiniJson.parseObject(m.register("{\"appId\":\"rate.test\",\"subscriptions\":[{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":50,\"fields\":[\"speed\",\"batteryVoltage\"]}]}","t"));
    m.updateTelemetry(new HashMap<String,Object>(){{put("speed",1);put("batteryVoltage",345.0);put("other",99);}});
    ActiveLinkManager.StreamHandle h=m.attachStream((String)pre.get("clientId"),(String)pre.get("sessionToken"));
    List<String> frames=Collections.synchronizedList(new ArrayList<>()); AtomicBoolean run=new AtomicBoolean(true);
    Thread rd=new Thread(()->{ while(run.get()){ try{String x=h.poll(100); if(x!=null) frames.add(x);}catch(Exception e){break;} } }); rd.start();
    // 先验证 attach 立即发初始快照
    long t0=System.currentTimeMillis(); while(System.currentTimeMillis()-t0<500 && frames.stream().noneMatch(s->s.contains("\"type\":\"telemetry\""))) Thread.sleep(5);
    check(frames.stream().anyMatch(s->s.contains("\"type\":\"telemetry\"")&&s.contains("\"speed\":1")&&!s.contains("other")),"initial telemetry snapshot on attach: "+frames);
    frames.clear(); Thread.sleep(120);
    long start=System.currentTimeMillis();
    for(int i=0;i<100;i++){ final int v=10+i; m.updateTelemetry(new HashMap<String,Object>(){{put("speed",v);}}); Thread.sleep(5); }
    long elapsed=System.currentTimeMillis()-start; Thread.sleep(120); run.set(false); rd.join(1000);
    List<String> tel=new ArrayList<>(); for(String s:frames) if(s.contains("\"type\":\"telemetry\"")) tel.add(s);
    long span=0; if(tel.size()>=2){ long first=((Number)MiniJson.parseObject(tel.get(0)).get("ts")).longValue(); long last=((Number)MiniJson.parseObject(tel.get(tel.size()-1)).get("ts")).longValue(); span=Math.max(1,last-first); }
    double hz= tel.size()>=2 ? (tel.size()-1)*1000.0/span : 0;
    System.out.println("telemetry frames="+tel.size()+" elapsedMs="+elapsed+" spanMs="+span+" effectiveHz="+String.format("%.1f",hz)); System.out.println("last="+tel.get(tel.size()-1));
    check(tel.size()>=5,"multiple high-rate frames:"+tel.size());
    check(hz>=15.0,"effective rate > old 5Hz cap (target 50Hz ceiling, source/OS jitter allowed): "+hz);
    check(tel.get(tel.size()-1).contains("\"speed\":107")||tel.get(tel.size()-1).contains("\"speed\":108")||tel.get(tel.size()-1).contains("\"speed\":109"),"latest value delivered (within rate-limit coalescing): "+tel.get(tel.size()-1));
    check(!tel.get(0).contains("other"),"field filter maintained");
    m.shutdown(); System.out.println(fails==0?"ALL HIGH-RATE TESTS PASSED":("FAILURES="+fails)); if(fails!=0) System.exit(1);
  }
}