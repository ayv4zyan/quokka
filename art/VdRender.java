import com.android.ide.common.vectordrawable.VdPreview;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/**
 * Renders VectorDrawable XML to PNG with the renderer the Android build tools use, so art/build.py
 * can compare what ships against the SVG it came from. Arguments: triples of input XML, output PNG
 * and the longest side in pixels.
 */
public class VdRender {
    public static void main(String[] args) throws Exception {
        for (int i = 0; i < args.length; i += 3) {
            StringBuilder errors = new StringBuilder();
            BufferedImage image = VdPreview.getPreviewFromVectorXml(
                    VdPreview.TargetSize.createFromMaxDimension(Integer.parseInt(args[i + 2])),
                    Files.readString(Path.of(args[i])),
                    errors);
            if (image == null || errors.length() > 0) {
                System.err.println(args[i] + ": " + errors);
                System.exit(1);
            }
            ImageIO.write(image, "png", new File(args[i + 1]));
        }
    }
}
