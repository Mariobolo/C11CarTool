import com.c11.cartool.link.*;
import java.nio.*;
import java.util.*;
public class NormalizerTest {
  static int fails=0;
  static void check(boolean ok,String msg){ System.out.println((ok?"PASS ":"FAIL ")+msg); if(!ok) fails++; }
  static String waitContains(ActiveLinkManager.StreamHandle h,String needle,long ms) throws Exception {
    long end=System.currentTimeMillis()+ms; while(System.currentTimeMillis()<end){ String m=h.poll(50); if(m==null) continue; if(m.contains(needle)) return m; }
    return null;
  }
  static String hex(double d){ ByteBuffer b=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN); b.putDouble(d); StringBuilder s=new StringBuilder(); for(byte x:b.array()) s.append(String.format("%02x",x&0xff)); return s.toString(); }
  public static void main(String[] a) throws Exception {
    ActiveLinkManager mgr=new ActiveLinkManager(10000,1000,2000,500,4,50);
    String body="{\"appId\":\"norm.test\",\"subscriptions\":[{\"topic\":\"signal.turn\",\"mode\":\"edge\"},{\"topic\":\"signal.hazard\",\"mode\":\"edge\"},{\"topic\":\"signal.fault.*\",\"mode\":\"edge\"},{\"topic\":\"signal.gear\",\"mode\":\"edge\"},{\"topic\":\"telemetry.vehicle\",\"mode\":\"continuous\",\"rateHz\":10,\"fields\":[\"speed\",\"gear\",\"batteryVoltage\",\"batteryCurrent\",\"energyRecoveryMode\",\"steeringAngle\",\"throttlePositionRaw\",\"tirePositionRaw\",\"tirePressureKpaRaw\",\"tireTempCRaw\",\"outsideTempC\",\"insideTempC\",\"ptcOutletTempRaw\",\"odometerKm\",\"brakeLampCtrlRaw\",\"adasAebModeRaw\",\"adasLkaModeRaw\",\"tirePressurePos0KpaRaw\",\"tireTempPos0CRaw\",\"tirePressurePos1KpaRaw\",\"tireTempPos1CRaw\",\"tirePressurePos2KpaRaw\",\"tireTempPos2CRaw\",\"tirePressurePos3KpaRaw\",\"tireTempPos3CRaw\"]}],\"callbacks\":[{\"method\":\"onTurn\",\"when\":\"signal.turn\"}]}";
    Map<String,Object> reg=MiniJson.parseObject(mgr.register(body,"t"));
    ActiveLinkManager.StreamHandle h=mgr.attachStream((String)reg.get("clientId"),(String)reg.get("sessionToken"));
    String hello=waitContains(h,"\"type\":\"hello\"",500); check(hello!=null,"hello");
    VehicleSignalNormalizer n=new VehicleSignalNormalizer(mgr);
    n.ingestLine("[MSG] evt=9106 len=4 data=00000000");
    n.ingestLine("[MSG] evt=9107 len=4 data=00000000");
    n.ingestLine("[MSG] evt=9108 len=4 data=00000000");
    Thread.sleep(80); check(h.poll(50)==null,"no turn event for initial off");
    n.ingestLine("[MSG] evt=9106 len=4 data=01000000");
    String e=waitContains(h,"\"topic\":\"signal.turn\"",500); check(e!=null && e.contains("\"value\":\"left\""),"left turn: "+e);
    String inv=waitContains(h,"\"method\":\"onTurn\"",500); check(inv!=null,"callback onTurn invoked");
    n.ingestLine("[MSG] evt=9107 len=4 data=01000000");
    String e2=waitContains(h,"\"value\":\"hazard\"",500); check(e2!=null && e2.contains("signal.turn"),"both turn -> hazard");
    n.ingestLine("[MSG] evt=9108 len=4 data=01000000");
    String hz=waitContains(h,"\"topic\":\"signal.hazard\"",500); check(hz!=null && hz.contains("\"value\":\"on\""),"hazard switch -> signal.hazard on");
    n.ingestLine("[MSG] evt=9106 len=4 data=00000000"); n.ingestLine("[MSG] evt=9107 len=4 data=00000000"); n.ingestLine("[MSG] evt=9108 len=4 data=00000000");
    Thread.sleep(100); List<String> rest=new ArrayList<>(); String x; while((x=h.poll(50))!=null) rest.add(x);
    check(rest.stream().anyMatch(s->s.contains("\"topic\":\"signal.turn\"") && s.contains("\"value\":\"off\"")),"turn off"); check(rest.stream().anyMatch(s->s.contains("signal.hazard") && s.contains("\"value\":\"off\"")),"hazard off");
    n.ingestHex(11108,"01000000"); String f=waitContains(h,"signal.fault.esp",500); check(f!=null && f.contains("\"value\":\"on\""),"ESP fault on: "+f);
    n.ingestHex(11108,"01000000"); Thread.sleep(80); check(h.poll(50)==null,"same fault value no duplicate event");
    n.ingestHex(11108,"00000000"); String f2=waitContains(h,"signal.fault.esp",500); check(f2!=null && f2.contains("\"value\":\"off\""),"ESP fault off");
    n.ingestHex(1110,"02000000"); String g=waitContains(h,"\"topic\":\"signal.gear\"",500); check(g!=null && g.contains("\"value\":\"2\""),"gear raw event");
    n.ingestHex(11166,hex(42.5)); n.ingestHex(3130,hex(392.6)); n.ingestHex(3131,hex(20.1234)); n.ingestHex(10109,"03000000"); n.ingestHex(6106,hex(-2.8));
    // [rc.11] 行驶识别只读字段：油门/里程/温度/TPMS/刹车灯/AEB-LKA 原始值
    n.ingestHex(1108,hex(17.5)); n.ingestHex(22100,"00000000"); n.ingestHex(22107,"d9000000"); n.ingestHex(22109,"01000000"); n.ingestHex(22100,"01000000"); n.ingestHex(22107,"dc000000"); n.ingestHex(22109,"02000000"); n.ingestHex(22100,"02000000"); n.ingestHex(22107,"e1000000"); n.ingestHex(22109,"03000000"); n.ingestHex(22100,"03000000"); n.ingestHex(22107,"e4000000"); n.ingestHex(22109,"0b000000"); n.ingestHex(28110,hex(5.0)); n.ingestHex(28158,hex(20.0)); n.ingestHex(33110,"23000000"); n.ingestHex(10103,"14810000"); n.ingestHex(9121,"01000000"); n.ingestHex(14128,"06000000"); n.ingestHex(14130,"01000000");
    // drain telemetry until contains all
    String tel=null; long end=System.currentTimeMillis()+800; while(System.currentTimeMillis()<end){ String m=h.poll(50); if(m!=null && m.contains("\"type\":\"telemetry\"")){ tel=m; if(m.contains("steeringAngle")&&m.contains("batteryCurrent")&&m.contains("odometerKm")&&m.contains("adasLkaModeRaw")&&m.contains("tirePressurePos2KpaRaw")&&m.contains("tireTempPos0CRaw")) break; } }
    check(tel!=null && tel.contains("\"speed\":42.5") && tel.contains("\"batteryVoltage\":392.6") && tel.contains("\"batteryCurrent\":20.123") && tel.contains("\"energyRecoveryMode\":3") && tel.contains("\"steeringAngle\":-2.8"),"telemetry decoded: "+tel);
    check(tel!=null && !tel.contains("motorVoltage") && !tel.contains("regenPower"),"unconfirmed signals not fabricated");
    check(tel!=null && tel.contains("\"throttlePositionRaw\":17.5") && tel.contains("\"tirePositionRaw\":3") && tel.contains("\"tirePressureKpaRaw\":228") && tel.contains("\"tireTempCRaw\":11") && tel.contains("\"outsideTempC\":5") && tel.contains("\"insideTempC\":20") && tel.contains("\"ptcOutletTempRaw\":35") && tel.contains("\"odometerKm\":33044") && tel.contains("\"brakeLampCtrlRaw\":1") && tel.contains("\"adasAebModeRaw\":6") && tel.contains("\"adasLkaModeRaw\":1") && tel.contains("\"tirePressurePos0KpaRaw\":217") && tel.contains("\"tireTempPos0CRaw\":1") && tel.contains("\"tirePressurePos1KpaRaw\":220") && tel.contains("\"tireTempPos1CRaw\":2") && tel.contains("\"tirePressurePos2KpaRaw\":225") && tel.contains("\"tireTempPos2CRaw\":3") && tel.contains("\"tirePressurePos3KpaRaw\":228") && tel.contains("\"tireTempPos3CRaw\":11"),"rc.11 drive-identified read-only telemetry: "+tel);
    System.out.println(fails==0?"ALL NORMALIZER TESTS PASSED":("FAILURES="+fails)); mgr.shutdown(); if(fails!=0) System.exit(1);
  }
}