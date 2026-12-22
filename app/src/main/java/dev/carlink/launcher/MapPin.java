package dev.carlink.launcher;

import java.util.BitSet;

/** Match a tapped 2GIS map badge against the actual row badges, never the list index. */
final class MapPin {
    private static boolean blue(int rgb) {
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
        return b > 155 && b - r > 110 && b - g > 38 && g > 68;
    }

    static BitSet at(int[] pixels, int width, int height, int x, int y) {
        int[] queue = new int[pixels.length];
        boolean[] visited = new boolean[pixels.length];
        for (int seed = 0; seed < pixels.length; seed++) {
            if (visited[seed] || !blue(pixels[seed])) continue;
            int left = width, top = height, right = 0, bottom = 0;
            queue[0] = seed;
            visited[seed] = true;
            int count = 1;
            for (int i = 0; i < count; i++) {
                int pos = queue[i], u = pos % width, v = pos / width;
                left = Math.min(left, u);
                top = Math.min(top, v);
                right = Math.max(right, u);
                bottom = Math.max(bottom, v);
                for (int d = 0; d < 4; d++) {
                    if ((d == 0 && u == 0) || (d == 1 && u == width - 1)) continue;
                    int next = pos + (d == 0 ? -1 : d == 1 ? 1 : d == 2 ? -width : width);
                    if (next >= 0 && next < pixels.length && !visited[next] && blue(pixels[next])) {
                        visited[next] = true;
                        queue[count++] = next;
                    }
                }
            }
            int w = right-left+1, h = bottom-top+1;
            if (w < 14 || Math.abs(w-h) > h*.15 || count < w*h*.45 || count > w*h*.86) continue;
            int cx = (left+right)/2, cy = (top+bottom)/2;
            if (Math.hypot(x-cx, y-cy) > w*.64) continue;
            BitSet glyph = extract(pixels, width, cx, cy, Math.min(w,h), true);
            if (glyph != null) return glyph;
        }
        return null;
    }

    static BitSet badge(int[] pixels, int size) {
        return extract(pixels, size, size/2, size/2, size, false);
    }

    private static BitSet extract(int[] p, int stride, int cx, int cy, int size, boolean light) {
        int radius = (int)(size*.375);
        int l = cx+radius, r = cx-radius, t = cy+radius, b = cy-radius;
        BitSet mask = new BitSet(p.length);
        for (int y = cy-radius; y <= cy+radius; y++) {
            for (int x = cx-radius; x <= cx+radius; x++) {
                if ((x-cx)*(x-cx)+(y-cy)*(y-cy) > radius*radius) continue;
                int index = y*stride+x, color = p[index];
                int green = color >> 8 & 255;
                if (light ? green < 185 : (color >>> 24) < 128 || green > 100) continue;
                mask.set(index);
                l = Math.min(x,l);
                r = Math.max(x,r);
                t = Math.min(y,t);
                b = Math.max(y,b);
            }
        }
        int w = r-l+1, h = b-t+1;
        if (h < size*.23 || h > size*.68 || w < 2) return null;
        BitSet result = new BitSet(32*32);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                int u = (int)Math.round((x-15.5)*h/32 + (l+r)*.5);
                int v = t+(2*y+1)*h/64;
                if (u >= l && u <= r && mask.get(v*stride+u)) result.set(y*32+x);
            }
        }
        return result;
    }

    static double score(BitSet a, BitSet b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0;
        BitSet common = (BitSet)a.clone();
        common.and(b);
        return 2.0*common.cardinality()/(a.cardinality()+b.cardinality());
    }
}
