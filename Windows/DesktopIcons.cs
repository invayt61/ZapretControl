using System.Drawing;
using System.Drawing.Imaging;
using System.Windows.Media.Imaging;
using System.Runtime.InteropServices;

namespace ZapretControl;

// Native pixel grid. The same artwork is used for desktop shortcuts and smaller list items.
public static class DesktopIcons
{
    public static BitmapSource Computer { get; } = Draw("computer");
    public static BitmapSource Profiles { get; } = Draw("profiles");
    public static BitmapSource Folder { get; } = Draw("folder");
    public static BitmapSource Disk { get; } = Draw("disk");
    public static BitmapSource Loupe { get; } = Draw("loupe");
    public static BitmapSource Mixer { get; } = Draw("mixer");
    public static BitmapSource Journal { get; } = Draw("journal");
    public static BitmapSource Plane { get; } = Draw("plane");
    public static BitmapSource Buddy { get; } = Draw("buddy");
    public static BitmapSource Logo { get; } = Draw("logo");

    private static BitmapSource Draw(string icon)
    {
        const int size = 40;
        using var bmp = new Bitmap(size, size, PixelFormat.Format32bppPArgb);
        using var g = Graphics.FromImage(bmp);
        var black = Brushes.Black;
        var white = Brushes.White;
        using var yellow = new SolidBrush(Color.FromArgb(255, 242, 125));
        using var shade = new SolidBrush(Color.FromArgb(214, 174, 60));
        void Fill(int x, int y, int w, int h, Brush? brush = null) =>
            g.FillRectangle(brush ?? black, x, y, w, h);
        void Box(int x, int y, int w, int h, Brush? brush = null)
        {
            Fill(x,y,w,h);
            Fill(x+1,y+1,w-2,h-2,brush ?? white);
        }
        void Line(int x, int y, int toX, int toY) => g.DrawLine(Pens.Black,x,y,toX,toY);
        void Dot(int x, int y, int w, int h, Brush? brush = null)
        {
            g.FillEllipse(brush ?? white,x,y,w,h);
            g.DrawEllipse(Pens.Black,x,y,w,h);
        }
        void Shape(Brush brush, params Point[] points)
        {
            g.FillPolygon(brush, points);
            g.DrawPolygon(Pens.Black, points);
        }
        void Stipple(int x, int y, int w, int h)
        {
            for (int i = 0; i < w; i++)
            for (int j = i % 2; j < h; j+=2) Fill(x+i,y+j,1,1);
        }

        switch (icon)
        {
            case "computer":
                Fill(8,5,26,31);
                Box(9,31,22,6);
                Shape(white,new(8,2),new(30,2),new(32,4),new(32,32),new(6,32),new(6,4));
                Stipple(7,29,25,3);
                Box(9,5,20,17);
                Box(10,6,18,15);
                Fill(14,10,2,3); Fill(22,10,2,3);
                Line(19,10,18,14); Fill(18,14,2,1);
                Line(15,16,17,18); Line(17,18,21,18); Line(21,18,23,16);
                Fill(19,25,10,2); Fill(9,25,2,2);
                Fill(4,36,31,1);
                break;
            case "profiles":
                for (int j=0; j<3; j++)
                {
                    int y = 10+j*7;
                    Shape(white,new(2,y),new(19,y-8),new(37,y),new(37,y+4),new(20,y+13),new(2,y+4));
                    Line(2,y,20,y+9); Line(20,y+9,37,y); Line(20,y+9,20,y+13);
                    for(int i=1;i<17;i+=2) Fill(20+i,y+10-i/2,1,2);
                }
                Line(12,10,18,13); Line(18,13,26,8); Line(12,11,18,14); Line(18,14,26,9);
                break;
            case "folder":
                Fill(4,13,34,21);
                Shape(white,new(3,14),new(3,11),new(7,7),new(15,7),new(20,12),new(35,12),new(36,13),new(36,32),new(3,32));
                Line(3,12,20,12);
                Fill(4,14,31,1);
                break;
            case "disk":
                Fill(6,5,30,32);
                Shape(white,new(4,3),new(30,3),new(35,8),new(35,35),new(4,35));
                Box(10,3,18,11); Stipple(11,4,16,9); Box(21,4,5,9);
                Box(8,17,23,19);
                Fill(18,19,4,7);
                Shape(black,new(13,25),new(26,25),new(20,31));
                Fill(13,32,14,1); Fill(6,31,1,2);
                break;
            case "loupe":
                Shape(black,new(21,25),new(26,20),new(38,32),new(38,35),new(35,38),new(32,38));
                g.DrawLine(Pens.White,27,24,36,33);
                Dot(3,3,25,25); Dot(2,2,25,25); Dot(4,4,21,21);
                Line(6,15,10,15); Line(10,15,13,9); Line(13,9,16,20); Line(16,20,19,14); Line(19,14,23,14);
                break;
            case "mixer":
                Fill(4,8,34,27); Box(2,6,35,28);
                Stipple(3,7,33,3);
                for (int i = 0; i < 3; i++)
                {
                    int x = 9+10*i;
                    int y = i==0 ? 17 : i==1 ? 24 : 13;
                    Fill(x,12,2,18);
                    for(int j=13;j<30;j+=3) Fill(x-3,j,2,1);
                    Fill(x-2,y+1,8,6); Box(x-3,y,8,6); Fill(x-2,y+2,6,1);
                }
                break;
            case "journal":
                Fill(8,5,25,32); Box(6,3,26,33);
                for (int i=6; i<=33; i+=5) Box(4,i,6,3);
                for (int i=9; i<=29; i+=4) Fill(13,i,i==29 ? 7 : 14,1);
                Shape(white,new(19,31),new(20,25),new(33,12),new(38,17),new(25,30));
                Line(20,25,25,30); Line(31,14,36,19); Line(23,27,32,18);
                Fill(19,30,3,2);
                break;
            case "plane":
                Shape(white,new(1,17),new(38,3),new(31,34),new(20,26),new(14,32),new(12,21));
                Shape(black,new(12,21),new(33,7),new(16,23),new(14,31));
                Line(16,23,20,26); Line(16,23,15,30); Line(31,34,38,4);
                break;
            case "buddy":
                Fill(10,35,21,1); Fill(7,36,27,1);
                Shape(shade,new(5,15),new(33,12),new(36,31),new(32,34),new(8,34));
                Shape(yellow,new(4,12),new(8,8),new(31,8),new(34,30),new(7,31));
                Fill(9,29,22,1,shade);
                Line(18,8,17,4); Dot(15,1,4,4,yellow);
                Fill(7,13,24,11); Fill(9,12,20,13);
                Dot(9,12,9,10); Dot(20,12,9,10);
                Fill(11,15,4,5); Fill(22,15,4,5);
                Fill(12,15,1,1,white); Fill(23,15,1,1,white);
                Fill(17,27,5,1); Fill(16,26,1,1); Fill(22,26,1,1);
                break;
            case "logo":
                Dot(1,1,37,37,black);
                Shape(white,new(10,10),new(30,10),new(18,23),new(29,23),new(29,30),new(8,30),new(20,16),new(10,16));
                break;
        }
        var data = bmp.LockBits(new Rectangle(0,0,size,size),ImageLockMode.ReadOnly,PixelFormat.Format32bppPArgb);
        var pixels = new byte[size*size*4];
        Marshal.Copy(data.Scan0,pixels,0,pixels.Length);
        bmp.UnlockBits(data);
        var image = BitmapSource.Create(size,size,96,96,System.Windows.Media.PixelFormats.Pbgra32,null,pixels,size*4);
        image.Freeze();
        return image;
    }
}
