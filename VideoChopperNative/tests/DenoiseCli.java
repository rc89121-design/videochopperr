import com.videochopper.app.*;
import java.io.File;
public class DenoiseCli {
    public static void main(String[] a) throws Exception {
        double[] p = Engine.noiseParams(a[2]);
        long t0 = System.currentTimeMillis();
        Denoiser.process(new File(a[0]), new File(a[1]), p[0], p[1], (int) p[2], pct -> {});
        System.out.printf("java denoise done in %.1f s%n", (System.currentTimeMillis() - t0) / 1000.0);
    }
}
