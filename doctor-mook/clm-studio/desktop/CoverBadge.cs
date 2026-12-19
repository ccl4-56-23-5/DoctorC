using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace ClmStudio;

public static class CoverBadge
{
    public static BitmapSource Compose(string cover, string avatar)
    {
        BitmapSource Load(string path)
        {
            using var input = File.OpenRead(path);
            return BitmapFrame.Create(input, BitmapCreateOptions.IgnoreImageCache, BitmapCacheOption.OnLoad);
        }
        var background = Load(cover);
        var source = Load(avatar);
        int w = background.PixelWidth, h = background.PixelHeight;
        double edge = Math.Min(w, h);
        double radius = edge * .115, inset = edge * .04;
        var side = Math.Min(source.PixelWidth, source.PixelHeight);
        var crop = new CroppedBitmap(source, new Int32Rect((source.PixelWidth - side) / 2,
            (source.PixelHeight - side) / 2, side, side));
        var scale = Math.Min(1, Math.Ceiling(radius * 2) / side);
        var badge = new TransformedBitmap(crop, new ScaleTransform(scale, scale));
        var center = new Point(w - radius - inset, h - radius - inset);
        var visual = new DrawingVisual();
        RenderOptions.SetBitmapScalingMode(visual, BitmapScalingMode.HighQuality);
        using (var canvas = visual.RenderOpen())
        {
            canvas.DrawImage(background, new Rect(0, 0, w, h));
            canvas.DrawEllipse(new ImageBrush(badge) { Stretch = Stretch.UniformToFill },
                new Pen(Brushes.White, edge * .007), center, radius, radius);
        }
        var result = new RenderTargetBitmap(w, h, 96, 96, PixelFormats.Pbgra32);
        result.Render(visual);
        result.Freeze();
        return result;
    }

    public static void Save(BitmapSource image, string path)
    {
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(image));
        using var output = new FileStream(path, FileMode.CreateNew);
        encoder.Save(output);
    }
}
