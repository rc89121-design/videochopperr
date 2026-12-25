import com.videochopper.app.Engine;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class EngineTest {
    static final String FF = "/usr/local/bin/ffmpeg";
    static String run(List<String> args) throws Exception {
        List<String> cmd = new ArrayList<>(); cmd.add(FF); cmd.addAll(args);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        return code + "\n" + out;
    }
    static Engine.Info info(String path) throws Exception { return Engine.parseInfo(run(List.of("-i", path))); }
    static void check(String label, Engine.Options o, String src, String outro, String clean, String enc, double wantSeconds) throws Exception {
        Engine.Info mi = info(src);
        Engine.Info oi = outro == null ? null : info(outro);
        String dst = "/tmp/nt/" + label.replaceAll("\\W+", "_") + ".mp4";
        Engine.Plan plan = Engine.buildPlan(o, mi, oi, src, outro, clean, dst, enc, new Random(1));
        String res = run(plan.args);
        int code = Integer.parseInt(res.substring(0, res.indexOf('\n')));
        if (code != 0) { System.out.println("FAIL " + label + " (ffmpeg exit " + code + ")\n" + res.substring(Math.max(0, res.length() - 600))); return; }
        Engine.Info r = info(dst);
        boolean ok = Math.abs(r.duration - wantSeconds) < 0.15;
        System.out.printf("%s %-34s %.2fs (want %.2f) %dx%d audio=%b expected-progress=%.2f%n", ok ? "ok  " : "BAD ", label, r.duration, wantSeconds, r.width, r.height, r.hasAudio, plan.expectedSeconds);
    }
    public static void main(String[] a) throws Exception {
        String clip = "/tmp/vc/clip40.mp4", outro = "/tmp/vc/outro.mp4";
        System.out.println("parseTime: " + Engine.parseTime("45") + " " + Engine.parseTime("1:30") + " " + Engine.parseTime("1:02:03.5") + " " + Engine.parseTime(""));
        StringBuilder sb = new StringBuilder();
        for (double[] c : Engine.parseCuts("1:00-1:20; 3:05 to 3:30\n0:30-0:45, 50-70, 65-80")) sb.append(Arrays.toString(c));
        System.out.println("parseCuts: " + sb);
        try { Engine.parseCuts("nonsense"); System.out.println("BAD nonsense accepted"); } catch (IllegalArgumentException e) { System.out.println("parseCuts rejects: nonsense"); }
        System.out.println("num: " + Engine.num(3) + " " + Engine.num(1.5) + " " + Engine.num(0.0001) + " " + Engine.num(12.34567891));
        System.out.println("fmtTime: " + Engine.fmtTime(65.25) + " " + Engine.fmtTime(5));
        System.out.println("encoder pick: " + Engine.chooseEncoder(run(List.of("-hide_banner", "-encoders")).contains(" libx264 ") ? " libx264 " : ""));

        Engine.Options o = new Engine.Options();
        check("plain keep3 skip7", o, clip, null, null, "libx264", 12.04);

        o = new Engine.Options(); o.cuts = Engine.parseCuts("5-10, 20-25");
        check("cuts 5-10 and 20-25", o, clip, null, null, "libx264", 9.06);

        o = new Engine.Options(); o.keep = 6; o.skip = 4; o.cuts = Engine.parseCuts("5-10, 20-25");
        check("cuts keep6 skip4", o, clip, null, null, "libx264", 18.04);

        o = new Engine.Options(); o.start = 15;
        check("start at 15", o, clip, null, null, "libx264", 9.01);

        for (String mode : new String[]{"simple", "smooth", "quadrant"}) {
            o = new Engine.Options(); o.zoom = new Engine.Zoom(); o.zoom.mode = mode; o.zoom.amount = 1.5;
            o.zoom.every = 4; o.zoom.lasts = 3; o.zoom.transition = "quick";
            check("zoom " + mode, o, clip, null, null, "libx264", 12.04);
        }
        for (String fl : new String[]{"horizontal", "vertical", "both"}) {
            o = new Engine.Options(); o.flip = fl;
            check("flip " + fl, o, clip, null, null, "libx264", 12.04);
        }
        o = new Engine.Options(); o.gainDb = 6;
        check("volume +6 dB", o, clip, null, null, "libx264", 12.04);

        o = new Engine.Options(); o.start = 5; o.cuts = Engine.parseCuts("10-15, 20-25"); o.gainDb = 3; o.flip = "horizontal";
        o.zoom = new Engine.Zoom(); o.zoom.mode = "quadrant"; o.zoom.every = 4; o.zoom.lasts = 3; o.zoom.transition = "quick";
        check("everything + end clip", o, clip, outro, null, "libx264", 13.03);

        o = new Engine.Options();
        check("end clip only", o, clip, outro, null, "libx264", 16.04);

        // mpeg4 fallback encoder
        check("fallback encoder mpeg4", new Engine.Options(), clip, null, null, "mpeg4", 12.04);

        // no-audio source with and without end clip
        run(List.of("-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=25:duration=20", "-c:v", "libx264", "/tmp/nt/noaudio.mp4"));
        check("no-audio source", new Engine.Options(), "/tmp/nt/noaudio.mp4", null, null, "libx264", 6.0);
        check("no-audio source + end clip", new Engine.Options(), "/tmp/nt/noaudio.mp4", outro, null, "libx264", 10.0);

        // errors
        try { o = new Engine.Options(); o.start = 99; Engine.buildPlan(o, info(clip), null, clip, null, null, "/tmp/nt/x.mp4", "libx264", new Random()); System.out.println("BAD no error"); }
        catch (IllegalStateException e) { System.out.println("ok   start past end -> " + e.getMessage()); }
        try { o = new Engine.Options(); o.cuts = Engine.parseCuts("0-100"); Engine.buildPlan(o, info(clip), null, clip, null, null, "/tmp/nt/x.mp4", "libx264", new Random()); System.out.println("BAD no error"); }
        catch (IllegalStateException e) { System.out.println("ok   all cut -> " + e.getMessage()); }
    }
}
