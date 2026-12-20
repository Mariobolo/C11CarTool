import com.c11.linkclient.ActiveLinkClient;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
public class ClientMockTest {
  static int fails=0; static void check(boolean ok,String m){System.out.println((ok?"PASS ":"FAIL ")+m); if(!ok) fails++;}
  public static void main(String[] a) throws Exception {
    AtomicInteger regs=new AtomicInteger(), renews=new AtomicInteger(), streams=new AtomicInteger();
    List<String> msgs=Collections.synchronizedList(new ArrayList<>());
    HttpServer srv=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    int port=srv.getAddress().getPort();
    srv.createContext("/api/link/register", ex -> {
      String body=new String(ex.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
      regs.incrementAndGet();
      boolean isRenew=body.contains("\"clientId\":\"c1\"");
      if(isRenew) renews.incrementAndGet();
      String resp=isRenew
        ? "{\"success\":true,\"protocol\":\"c11-link/1\",\"clientId\":\"c1\",\"sessionToken\":\"s1\",\"leaseTtlMs\":1000,\"warnBeforeMs\":200,\"renewAfterMs\":250,\"expiresAt\":1}"
        : "{\"success\":true,\"protocol\":\"c11-link/1\",\"clientId\":\"c1\",\"sessionToken\":\"s1\",\"leaseTtlMs\":1000,\"warnBeforeMs\":200,\"renewAfterMs\":250,\"streamUrl\":\"/api/link/stream?t=tok&clientId=c1&sessionToken=s1\"}";
      byte[] rb=resp.getBytes(StandardCharsets.UTF_8); ex.getResponseHeaders().set("Content-Type","application/json"); ex.sendResponseHeaders(200,rb.length); ex.getResponseBody().write(rb); ex.close();
    });
    srv.createContext("/api/link/stream", ex -> {
      streams.incrementAndGet(); ex.getResponseHeaders().set("Content-Type","text/event-stream"); ex.sendResponseHeaders(200,0);
      OutputStream os=ex.getResponseBody();
      os.write("data: {\"type\":\"hello\",\"protocol\":\"c11-link/1\"}\n\n".getBytes(StandardCharsets.UTF_8)); os.flush();
      try{Thread.sleep(400);}catch(Exception ignored){}
      os.write("data: {\"type\":\"invoke\",\"method\":\"openCamera\"}\n\n".getBytes(StandardCharsets.UTF_8)); os.flush();
      try{Thread.sleep(600);}catch(Exception ignored){}
      os.close(); ex.close();
    });
    srv.createContext("/api/link/unregister", ex -> { byte[] rb="{\"success\":true}".getBytes(); ex.sendResponseHeaders(200,rb.length); ex.getResponseBody().write(rb); ex.close(); });
    srv.start();
    ActiveLinkClient c=new ActiveLinkClient("http://127.0.0.1:"+port,"tok","com.test.app","Test App","1.0", msg -> msgs.add(msg));
    c.subscribeEdge("signal.turn").subscribeContinuous("telemetry.vehicle",10,"speed").callback("openCamera","signal.turn"); c.start();
    long end=System.currentTimeMillis()+2500;
    while(System.currentTimeMillis()<end && (msgs.size()<2 || renews.get()<1)) Thread.sleep(50);
    check(regs.get()>=1,"registered"); check(renews.get()>=1,"auto renewed without lease_expiring (renews="+renews+")"); check(streams.get()>=1,"SSE stream opened");
    check(msgs.stream().anyMatch(s->s.contains("hello")),"client received hello"); check(msgs.stream().anyMatch(s->s.contains("invoke")&&s.contains("openCamera")),"client received invoke");
    c.stop(); srv.stop(0); Thread.sleep(200);
    System.out.println(fails==0?"ALL CLIENT MOCK TESTS PASSED":("FAILURES="+fails)); if(fails!=0) System.exit(1);
  }
}