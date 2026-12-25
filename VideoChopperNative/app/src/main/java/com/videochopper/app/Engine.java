package com.videochopper.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The editing brain of Video Chopper (no Android code, so it can be tested anywhere).
 * It turns the person's settings into one ffmpeg command. Port of the desktop app.
 */
public final class Engine {
    private Engine() {}

    public static final int SR = 44100;

    // ------------------------------------------------------------------ data
    public static final class Info {
        public double duration = -1;   // seconds, -1 = unknown
        public int width = 0, height = 0;
        public double fps = 25;
        public boolean hasAudio = false;
    }

    public static final class Zoom {
        public String mode;            // "simple" | "smooth" | "quadrant"
        public double amount = 1.3;    // simple, smooth
        public double every = 20, lasts = 5;  // quadrant
        public String transition = "smooth";  // quadrant: "smooth" | "quick"
    }

    public static final class Options {
        public double keep = 3, skip = 7, start = 0;
        public List<double[]> cuts = new ArrayList<>();
        public Zoom zoom = null;
        public String flip = "none";   // none | horizontal | vertical | both
        public String noise = "off";   // off | light | medium | strong
        public double gainDb = 0;
    }

    public static final class Plan {
        public List<String> args = new ArrayList<>();
        public double expectedSeconds = 0;
    }

    // ---------------------------------------------------------------- helpers
    /** Number as text for ffmpeg expressions: always a dot, never scientific notation. */
    public static String num(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e12) return Long.toString((long) v);
        String s = String.format(Locale.US, "%.4f", v);
        s = s.replaceAll("0+$", "");
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String f(String fmt, Object... a) { return String.format(Locale.US, fmt, a); }

    /** "90", "1:30" or "1:02:03" (decimals allowed) to seconds. */
    public static double parseTime(String text) {
        text = text == null ? "" : text.trim();
        if (text.isEmpty()) return 0;
        String[] parts = text.split(":", -1);
        if (parts.length > 3) throw new IllegalArgumentException("bad time");
        double total = 0;
        for (String p : parts) {
            double v;
            try { v = Double.parseDouble(p.trim()); } catch (NumberFormatException e) { throw new IllegalArgumentException("bad time"); }
            if (v < 0 || Double.isNaN(v)) throw new IllegalArgumentException("bad time");
            total = total * 60 + v;
        }
        return total;
    }

    /** "1:00-1:20, 3:05-3:30" to sorted, merged [start, end] pairs. */
    public static List<double[]> parseCuts(String text) {
        List<double[]> cuts = new ArrayList<>();
        for (String part : (text == null ? "" : text).split("[,;\\n]+")) {
            part = part.trim();
            if (part.isEmpty()) continue;
            String[] h = part.split("\\s*(?:-|\u2013|\\bto\\b)\\s*", -1);
            if (h.length != 2) throw new IllegalArgumentException(part);
            double a = parseTime(h[0]), b = parseTime(h[1]);
            if (b <= a) throw new IllegalArgumentException(part);
            cuts.add(new double[]{a, b});
        }
        cuts.sort((x, y) -> Double.compare(x[0], y[0]));
        List<double[]> merged = new ArrayList<>();
        for (double[] c : cuts) {
            if (!merged.isEmpty() && c[0] <= merged.get(merged.size() - 1)[1]) {
                double[] last = merged.get(merged.size() - 1);
                last[1] = Math.max(last[1], c[1]);
            } else merged.add(new double[]{c[0], c[1]});
        }
        return merged;
    }

    public static String fmtTime(double t) {
        t = Math.max(0, t);
        int m = (int) (t / 60);
        double s = t - m * 60;
        return f("%d:%05.2f", m, s);
    }

    /** Read duration, size, frame rate and audio presence from the text ffmpeg prints for "-i file". */
    public static Info parseInfo(String log) {
        Info info = new Info();
        if (log == null) return info;
        Matcher m = Pattern.compile("Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)").matcher(log);
        if (m.find()) info.duration = Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
        m = Pattern.compile("Video:.*?,\\s*(\\d{2,5})x(\\d{2,5})").matcher(log);
        if (m.find()) {
            info.width = Integer.parseInt(m.group(1));
            info.height = Integer.parseInt(m.group(2));
            Matcher r = Pattern.compile("rotation of (-?\\d+(?:\\.\\d+)?) degrees").matcher(log);
            if (r.find() && Math.abs(Math.round(Double.parseDouble(r.group(1)))) % 180 == 90) {
                int t = info.width; info.width = info.height; info.height = t;  // phone video stored sideways
            }
        }
        m = Pattern.compile("([\\d.]+)\\s*fps").matcher(log);
        if (m.find()) { try { info.fps = Double.parseDouble(m.group(1)); } catch (NumberFormatException ignored) {} }
        info.hasAudio = log.contains("Audio:");
        return info;
    }

    // --------------------------------------------------------------- filters
    public static String patternCondition(double start, double cycle, double keep, List<double[]> cuts) {
        if (cuts.isEmpty())
            return "gte(t," + num(start) + ")*lt(mod(t-" + num(start) + "," + num(cycle) + ")," + num(keep) + ")";
        StringBuilder removed = new StringBuilder(), outside = new StringBuilder();
        double removedBeforeStart = 0;
        for (double[] c : cuts) {
            double a = c[0], b = c[1];
            if (removed.length() > 0) { removed.append("+"); outside.append("*"); }
            removed.append("min(max(t-").append(num(a)).append(",0),").append(num(b - a)).append(")");
            outside.append("(1-between(t,").append(num(a)).append(",").append(num(b)).append("))");
            removedBeforeStart += Math.min(Math.max(start - a, 0), b - a);
        }
        double te0 = start - removedBeforeStart;
        return "st(0,t-(" + removed + "));gte(t," + num(start) + ")*" + outside
                + "*lt(mod(ld(0)-" + num(te0) + "," + num(cycle) + ")," + num(keep) + ")";
    }

    public static String volumeFilter(double gainDb) {
        if (gainDb == 0) return "";
        String s = "volume=" + num(gainDb) + "dB";
        if (gainDb > 0) s += ",alimiter=limit=0.89:level=disabled";
        return s;
    }

    public static String flipFilter(String flip) {
        switch (flip) {
            case "horizontal": return "hflip";
            case "vertical": return "vflip";
            case "both": return "hflip,vflip";
            default: return "";
        }
    }

    public static String zoomFilter(int width, int height, Zoom z, Random rng) {
        int w = width - width % 2, h = height - height % 2;
        switch (z.mode) {
            case "simple": {
                int sw = (int) (w * z.amount / 2) * 2, sh = (int) (h * z.amount / 2) * 2;
                return "scale=" + sw + ":" + sh + ":flags=bicubic,crop=" + w + ":" + h + ",setsar=1";
            }
            case "smooth": {
                double p1 = 3 + rng.nextDouble() * 3, p2 = 1.5 + rng.nextDouble() * 2;
                double ph1 = rng.nextDouble() * 6.28, ph2 = rng.nextDouble() * 6.28;
                String zz = "(1+(" + num(z.amount) + "-1)*(0.5+0.25*sin(2*PI*t/" + f("%.3f", p1) + "+" + f("%.3f", ph1) + ")"
                        + "+0.25*sin(2*PI*t/" + f("%.3f", p2) + "+" + f("%.3f", ph2) + ")))";
                return "scale=w='" + w + "*" + zz + "':h='" + h + "*" + zz + "':eval=frame:flags=bicubic,crop=" + w + ":" + h + ",setsar=1";
            }
            default: { // quadrant
                double n = z.every, m = Math.min(z.lasts, n);
                double ease = Math.min("quick".equals(z.transition) ? 0.25 : 1.2, m / 3.0);
                double s1 = 1 + rng.nextDouble() * 999, s2 = 1 + rng.nextDouble() * 999;
                String calc = "st(0,floor(t/" + num(n) + "));"
                        + "st(1,t-ld(0)*" + num(n) + ");"
                        + "st(7,sin(ld(0)*12.9898+" + f("%.4f", s1) + ")*43758.5453);"
                        + "st(2,(ld(7)-floor(ld(7)))*(" + num(n) + "-" + num(m) + "));"
                        + "st(6,max(0,min(1,min((ld(1)-ld(2))/" + f("%.3f", ease) + ",(ld(2)+" + num(m) + "-ld(1))/" + f("%.3f", ease) + "))));"
                        + "st(3,ld(6)*ld(6)*(3-2*ld(6)));"
                        + "st(7,sin(ld(0)*78.233+" + f("%.4f", s2) + ")*12345.6789);"
                        + "st(8,floor((ld(7)-floor(ld(7)))*4));"
                        + "st(9,1+ld(3));";
                String cx = "(0.5+ld(3)*(0.5*mod(ld(8),2)-0.25))";
                String cy = "(0.5+ld(3)*(0.5*floor(ld(8)/2)-0.25))";
                return "scale=w='" + calc + w + "*ld(9)':h='" + calc + h + "*ld(9)':eval=frame:flags=bicubic,"
                        + "crop=" + w + ":" + h + ":x='" + calc + cx + "*" + w + "*ld(9)-" + w + "/2':y='" + calc + cy + "*" + h + "*ld(9)-" + h + "/2',"
                        + "setsar=1";
            }
        }
    }

    /** Seconds the finished main part will last (before any end clip). */
    public static double expectedSeconds(double total, Options o) {
        if (total <= 0) return 0;
        if (o.start >= total)
            throw new IllegalStateException("The start time (" + num(o.start) + " s) is after the end of the video (" + Math.round(total) + " s).");
        double removed = 0;
        for (double[] c : o.cuts) removed += Math.max(0, Math.min(c[1], total) - Math.max(c[0], o.start));
        double left = total - o.start - removed;
        if (left <= 0) throw new IllegalStateException("Nothing is left of the video after the cuts.");
        double cycle = o.keep + o.skip;
        double full = Math.floor(left / cycle), rest = left - full * cycle;
        return full * o.keep + Math.min(rest, o.keep);
    }

    public static String videoEncoderArgs(String encoder, int width, int height, List<String> out) {
        switch (encoder) {
            case "libx264":
                out.add("-c:v"); out.add("libx264"); out.add("-crf"); out.add("18"); out.add("-preset"); out.add("medium");
                break;
            case "h264_mediacodec": {
                long bps = Math.max(2_000_000L, Math.min(20_000_000L, (long) width * height * 4L));
                out.add("-c:v"); out.add("h264_mediacodec"); out.add("-b:v"); out.add(Long.toString(bps));
                break;
            }
            default:
                out.add("-c:v"); out.add("mpeg4"); out.add("-q:v"); out.add("3");
        }
        out.add("-pix_fmt"); out.add("yuv420p");
        return encoder;
    }

    /**
     * Build the ffmpeg arguments (without the "ffmpeg" word).
     * srcArg/outroArg are what goes after -i (a path, or an Android "saf:" string).
     * cleanRaw is an optional raw float32 stereo 44.1 kHz file with the noise-reduced audio.
     */
    public static Plan buildPlan(Options o, Info main, Info outro, String srcArg, String outroArg,
                                 String cleanRaw, String dstPath, String encoder, Random rng) {
        double cycle = o.keep + o.skip;
        String cond = patternCondition(o.start, cycle, o.keep, o.cuts);
        String vf = "select='" + cond + "',setpts=N/FRAME_RATE/TB";
        String af = "aselect='" + cond + "',asetpts=N/SR/TB";
        String flip = flipFilter(o.flip);
        if (!flip.isEmpty()) vf += "," + flip;
        if (o.zoom != null) {
            if (main.width <= 0 || main.height <= 0) throw new IllegalStateException("Could not read the video size for zoom.");
            vf += "," + zoomFilter(main.width, main.height, o.zoom, rng);
        }
        Plan plan = new Plan();
        double expected = main.duration > 0 ? expectedSeconds(main.duration, o) : 0;
        String vol = volumeFilter(o.gainDb);
        if (!vol.isEmpty() && outro == null) af += "," + vol;

        List<String> a = plan.args;
        a.add("-y");
        String rawFmt = "f32le";
        boolean useClean = cleanRaw != null;
        int ow = main.width, oh = main.height;

        if (outro == null && !useClean) {
            a.add("-i"); a.add(srcArg);
            a.add("-vf"); a.add(vf);
            if (main.hasAudio) { a.add("-af"); a.add(af); }
        } else if (outro == null) {
            a.add("-i"); a.add(srcArg);
            a.add("-f"); a.add(rawFmt); a.add("-ar"); a.add(Integer.toString(SR)); a.add("-ac"); a.add("2"); a.add("-i"); a.add(cleanRaw);
            a.add("-filter_complex"); a.add("[0:v]" + vf + "[v];[1:a]" + af + "[a]");
            a.add("-map"); a.add("[v]"); a.add("-map"); a.add("[a]");
        } else {
            if (main.width <= 0 || main.height <= 0) throw new IllegalStateException("Could not read the video size to attach the end clip.");
            if (outro.duration <= 0) throw new IllegalStateException("Could not read the end clip.");
            int w = main.width - main.width % 2, h = main.height - main.height % 2;
            ow = w; oh = h;
            String aFmt = "aformat=sample_rates=44100:channel_layouts=stereo";
            a.add("-i"); a.add(srcArg); a.add("-i"); a.add(outroArg);
            int nxt = 2;
            String mainA = "[0:a]";
            boolean mainHasAudio = main.hasAudio;
            if (useClean) {
                a.add("-f"); a.add(rawFmt); a.add("-ar"); a.add(Integer.toString(SR)); a.add("-ac"); a.add("2"); a.add("-i"); a.add(cleanRaw);
                mainA = "[" + nxt + ":a]"; nxt++; mainHasAudio = true;
            } else if (!mainHasAudio) {
                a.add("-f"); a.add("lavfi"); a.add("-t"); a.add(f("%.3f", expected > 0 ? expected : 1)); a.add("-i"); a.add("anullsrc=r=44100:cl=stereo");
                mainA = "[" + nxt + ":a]"; nxt++;
            }
            String outroA = "[1:a]";
            if (!outro.hasAudio) {
                a.add("-f"); a.add("lavfi"); a.add("-t"); a.add(f("%.3f", outro.duration)); a.add("-i"); a.add("anullsrc=r=44100:cl=stereo");
                outroA = "[" + nxt + ":a]"; nxt++;
            }
            String fps = num(main.fps);
            String norm = "scale=" + w + ":" + h + ":force_original_aspect_ratio=decrease,pad=" + w + ":" + h + ":(ow-iw)/2:(oh-ih)/2,setsar=1,fps=" + fps + ",format=yuv420p";
            String graph = "[0:v]" + vf + ",scale=" + w + ":" + h + ",setsar=1,fps=" + fps + ",format=yuv420p[v0];"
                    + mainA + (mainHasAudio ? af : "anull") + "," + aFmt + "[a0];"
                    + "[1:v]" + norm + "[v1];"
                    + outroA + aFmt + "[a1];"
                    + "[v0][a0][v1][a1]concat=n=2:v=1:a=1[v][ac];[ac]" + (vol.isEmpty() ? "anull" : vol) + "[a]";
            a.add("-filter_complex"); a.add(graph);
            a.add("-map"); a.add("[v]"); a.add("-map"); a.add("[a]");
            if (expected > 0) expected += outro.duration;
        }
        videoEncoderArgs(encoder, ow, oh, a);
        a.add("-c:a"); a.add("aac"); a.add("-b:a"); a.add("192k");
        a.add("-movflags"); a.add("+faststart");
        a.add(dstPath);
        plan.expectedSeconds = expected;
        return plan;
    }

    // ---------------------------------------------------------------- noise
    /** {scale, floor, smoothing} for a level, or null when off. */
    public static double[] noiseParams(String level) {
        switch (level) {
            case "light": return new double[]{0.8, 0.30, 3};
            case "medium": return new double[]{1.3, 0.20, 3};
            case "strong": return new double[]{2.0, 0.12, 3};
            default: return null;
        }
    }

    /** Pick the best H.264 encoder this ffmpeg build has. */
    public static String chooseEncoder(String encodersListing) {
        String t = encodersListing == null ? "" : encodersListing;
        if (t.contains(" libx264 ")) return "libx264";
        if (t.contains(" h264_mediacodec ")) return "h264_mediacodec";
        return "mpeg4";
    }
}
