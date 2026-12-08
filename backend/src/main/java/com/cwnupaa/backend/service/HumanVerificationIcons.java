package com.cwnupaa.backend.service;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.regex.Pattern;

final class HumanVerificationIcons {
    static final int WIDTH = 448;
    static final int HEIGHT = 224;

    private static final int COLUMNS = 4;
    private static final int ROWS = 2;
    private static final int JITTER = 12;
    private static final int HIT_RADIUS = 29;
    private static final Pattern COORDINATES = Pattern.compile("([0-9]{1,3}),([0-9]{1,3})");
    private static final Color[] INK = {
        new Color(77, 65, 106), new Color(57, 78, 105),
        new Color(100, 69, 99), new Color(57, 91, 96),
    };
    private static final Color[] TEXTURE = {
        new Color(255, 255, 255, 150), new Color(199, 191, 216, 55),
        new Color(169, 187, 206, 45), new Color(202, 183, 200, 43),
    };

    private enum Icon {
        STAR("星星"), HEART("爱心"), LEAF("叶子"), MOON("月亮"), UMBRELLA("雨伞"),
        KEY("钥匙"), CLOUD("云朵"), NOTE("音符"), LIGHTNING("闪电"), HOUSE("房子");

        private final String label;

        Icon(String label) {
            this.label = label;
        }
    }

    record Target(int x, int y) {
        boolean matches(String answer) {
            if (answer == null || answer.length() > 7) return false;
            var coordinates = COORDINATES.matcher(answer);
            if (!coordinates.matches()) return false;
            int submittedX = Integer.parseInt(coordinates.group(1));
            int submittedY = Integer.parseInt(coordinates.group(2));
            if (submittedX >= WIDTH || submittedY >= HEIGHT) return false;
            int dx = submittedX - x;
            int dy = submittedY - y;
            return dx * dx + dy * dy <= HIT_RADIUS * HIT_RADIUS;
        }
    }

    record Puzzle(BufferedImage image, String prompt, Target target) {}

    private HumanVerificationIcons() {}

    static Puzzle generate(SecureRandom random) {
        var icons = new ArrayList<>(Arrays.asList(Icon.values()));
        Collections.shuffle(icons, random);
        int targetIndex = random.nextInt(COLUMNS * ROWS);

        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        Target target = null;
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            paintBackground(graphics, random);
            int cellWidth = WIDTH / COLUMNS;
            int cellHeight = HEIGHT / ROWS;
            for (int index = 0; index < COLUMNS * ROWS; index++) {
                int x = (index % COLUMNS) * cellWidth + cellWidth / 2 + random.nextInt(2 * JITTER + 1) - JITTER;
                int y = (index / COLUMNS) * cellHeight + cellHeight / 2 + random.nextInt(2 * JITTER + 1) - JITTER;
                paintIcon(graphics, icons.get(index), x, y, random);
                if (index == targetIndex) target = new Target(x, y);
            }
        } finally {
            graphics.dispose();
        }
        return new Puzzle(image, "请点击图中的「" + icons.get(targetIndex).label + "」", target);
    }

    private static void paintBackground(Graphics2D graphics, SecureRandom random) {
        graphics.setPaint(new GradientPaint(0, 0, new Color(247, 246, 250),
                WIDTH, HEIGHT, new Color(228, 232, 240)));
        graphics.fillRect(0, 0, WIDTH, HEIGHT);

        for (int index = 0; index < 38; index++) {
            int diameter = 7 + random.nextInt(52);
            graphics.setColor(TEXTURE[random.nextInt(TEXTURE.length)]);
            graphics.fillOval(random.nextInt(WIDTH) - diameter / 2,
                    random.nextInt(HEIGHT) - diameter / 2, diameter, diameter);
        }
        graphics.setColor(new Color(255, 255, 255, 135));
        graphics.setStroke(new BasicStroke(1.4f));
        for (int index = 0; index < 7; index++) {
            double start = random.nextInt(HEIGHT);
            var wave = new Path2D.Double();
            wave.moveTo(0, start);
            wave.curveTo(WIDTH * .28, start + 52, WIDTH * .7, start - 39, WIDTH, start + 16);
            graphics.draw(wave);
        }
    }

    private static void paintIcon(Graphics2D graphics, Icon icon, int x, int y, SecureRandom random) {
        graphics.setColor(new Color(255, 255, 255, 100));
        graphics.fillOval(x - 34, y - 34, 68, 68);

        var transform = new AffineTransform();
        transform.translate(x, y);
        transform.rotate(Math.toRadians(random.nextInt(25) - 12));
        double scale = .88 + random.nextInt(23) / 100.0;
        transform.scale(scale, scale);
        graphics.setColor(INK[random.nextInt(INK.length)]);
        graphics.fill(transform.createTransformedShape(shape(icon)));
    }

    private static Shape shape(Icon icon) {
        return switch (icon) {
            case STAR -> star();
            case HEART -> heart();
            case LEAF -> leaf();
            case MOON -> subtract(new Ellipse2D.Double(-21, -23, 44, 46), new Ellipse2D.Double(-2, -30, 40, 44));
            case UMBRELLA -> umbrella();
            case KEY -> key();
            case CLOUD -> cloud();
            case NOTE -> note();
            case LIGHTNING -> polygon(3, -24, -17, 2, -4, 2, -9, 24, 18, -6, 4, -6, 10, -24);
            case HOUSE -> subtract(polygon(0, -24, 25, -2, 18, -2, 18, 22, -18, 22, -18, -2, -25, -2),
                    new Rectangle2D.Double(-5, 7, 10, 16));
        };
    }

    private static Shape star() {
        var path = new Path2D.Double();
        for (int point = 0; point < 10; point++) {
            double angle = -Math.PI / 2 + point * Math.PI / 5;
            double radius = point % 2 == 0 ? 24 : 11;
            double x = radius * Math.cos(angle);
            double y = radius * Math.sin(angle);
            if (point == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.closePath();
        return path;
    }

    private static Shape heart() {
        var path = new Path2D.Double();
        path.moveTo(0, 21);
        path.curveTo(-7, 16, -24, 3, -24, -8);
        path.curveTo(-24, -21, -9, -25, 0, -13);
        path.curveTo(9, -25, 24, -21, 24, -8);
        path.curveTo(24, 3, 7, 16, 0, 21);
        path.closePath();
        return path;
    }

    private static Shape leaf() {
        var path = new Path2D.Double();
        path.moveTo(-19, 19);
        path.curveTo(-24, 0, -8, -21, 23, -22);
        path.curveTo(24, 7, 5, 22, -19, 19);
        path.closePath();
        var vein = new Path2D.Double();
        vein.moveTo(-19, 19);
        vein.quadTo(0, -2, 12, -12);
        return subtract(path, stroke(vein, 2));
    }

    private static Shape umbrella() {
        var stem = new Path2D.Double();
        stem.moveTo(0, -2);
        stem.lineTo(0, 13);
        stem.curveTo(0, 22, -10, 24, -11, 16);
        return union(new Arc2D.Double(-24, -22, 48, 43, 0, 180, Arc2D.CHORD), stroke(stem, 4));
    }

    private static Shape key() {
        var handle = subtract(new Ellipse2D.Double(-24, -14, 27, 27), new Ellipse2D.Double(-17, -7, 13, 13));
        return union(handle, new RoundRectangle2D.Double(-2, -4, 26, 8, 4, 4),
                new Rectangle2D.Double(9, 1, 6, 8), new Rectangle2D.Double(19, 1, 5, 6));
    }

    private static Shape cloud() {
        return union(new RoundRectangle2D.Double(-24, -6, 48, 23, 23, 23),
                new Ellipse2D.Double(-17, -17, 23, 24), new Ellipse2D.Double(-3, -22, 25, 30));
    }

    private static Shape note() {
        var flag = new Path2D.Double();
        flag.moveTo(3, -22);
        flag.curveTo(8, -19, 11, -14, 20, -12);
        flag.curveTo(19, -6, 15, -4, 12, -5);
        flag.lineTo(3, -11);
        flag.closePath();
        return union(new Ellipse2D.Double(-18, 7, 23, 15), new Rectangle2D.Double(0, -22, 5, 37), flag);
    }

    private static Shape polygon(double... points) {
        var path = new Path2D.Double();
        path.moveTo(points[0], points[1]);
        for (int index = 2; index < points.length; index += 2) path.lineTo(points[index], points[index + 1]);
        path.closePath();
        return path;
    }

    private static Shape stroke(Shape shape, float width) {
        return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(shape);
    }

    private static Area subtract(Shape first, Shape second) {
        var area = new Area(first);
        area.subtract(new Area(second));
        return area;
    }

    private static Area union(Shape first, Shape... rest) {
        var area = new Area(first);
        for (Shape shape : rest) area.add(new Area(shape));
        return area;
    }
}
