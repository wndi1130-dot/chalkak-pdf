package com.chalkak.pdf;

import java.util.Arrays;

/** Hints are advisory. The shutter is always manual and never waits for detection. */
final class ScanQuality {
    enum Advice {
        SEARCH("종이 전체가 보이게 맞춰 주세요"),
        NEAR("종이가 조금 더 크게 보이게 해 주세요"),
        MARGIN("종이 밖 여백도 조금 보이게 해 주세요"),
        SHADOW("그림자가 져요. 빛의 방향을 바꿔 보세요"),
        GLARE("빛이 반사돼요. 각도를 조금 바꿔 보세요"),
        DARK("어두워요. 조금 더 밝혀 주세요"),
        LEVEL("휴대폰을 종이와 나란히 맞춰 보세요"),
        READY("테두리를 찾았어요. 찍어 주세요");

        final String text;
        Advice(String text) { this.text = text; }
    }

    private static boolean atEdge(Quad q) {
        for (float v : q.coordinates()) if (v < 0.014f || v > 0.986f) return true;
        return false;
    }

    static boolean canKeep(Page page) {
        return !page.review && !page.blurry && page.detected != null && !atEdge(page.crop) && Quad.area(page.crop.coordinates()) >= 0.14;
    }

    static int[] meteringBox(float x, float y, int sensorTurn, int displayTurn,
                             int width, int height, float bufferRatio) {
        int rotations = (sensorTurn - displayTurn + 4) % 4;
        for (int i = 0; i < rotations; i++) {
            float previous = x;
            x = y;
            y = 1 - previous;
        }
        float cropWidth = Math.min(width, height * bufferRatio);
        float cropHeight = Math.min(height, width / bufferRatio);
        int radius = Math.max(1, (int) (Math.min(cropWidth, cropHeight) * 0.095f));
        int centerX = Math.round((width - cropWidth) / 2 + cropWidth * x);
        int centerY = Math.round((height - cropHeight) / 2 + cropHeight * y);
        int left = Math.max(0, Math.min(width - 2*radius, centerX - radius));
        int top = Math.max(0, Math.min(height - 2*radius, centerY - radius));
        return new int[]{left, top, 2*radius, 2*radius};
    }

    static Advice advice(Quad detected, int[] raw, int w, int h) {
        Quad q = detected != null ? detected : Quad.FULL;
        int[] whites = new int[64];
        for (int i = 0; i < 64; i++) {
            double u = 0.08 + 0.84 * (i % 8 + .5) / 8;
            double v = 0.08 + 0.84 * (i / 8 + .5) / 8;
            double x = (q.x(0)*(1-u)+q.x(1)*u)*(1-v) + (q.x(3)*(1-u)+q.x(2)*u)*v;
            double y = (q.y(0)*(1-u)+q.y(1)*u)*(1-v) + (q.y(3)*(1-u)+q.y(2)*u)*v;
            int xx = Math.max(1, Math.min(w-2, (int) (x*w)));
            int yy = Math.max(1, Math.min(h-2, (int) (y*h)));
            for (int k = -1; k < 2; k++) for (int j = -1; j < 2; j++)
                whites[i] = Math.max(whites[i], PaperTone.gray(raw[xx+j+(yy+k)*w]));
        }
        Arrays.sort(whites);
        if (whites[57] < 104) return Advice.DARK;
        if (detected == null) return Advice.SEARCH;
        if (atEdge(q)) return Advice.MARGIN;
        if (Quad.area(q.coordinates()) < .20) return Advice.NEAR;
        if (whites[58] > 252 && whites[32] < 182) return Advice.GLARE;
        if (whites[55] - whites[8] > 90) return Advice.SHADOW;
        for (int i = 0; i < 2; i++) {
            double a = Math.hypot((q.x(i)-q.x(i+1))*w,(q.y(i)-q.y(i+1))*h);
            double b = Math.hypot((q.x(i+2)-q.x((i+3)%4))*w,(q.y(i+2)-q.y((i+3)%4))*h);
            if (Math.min(a,b) < .68 * Math.max(a,b)) return Advice.LEVEL;
        }
        return Advice.READY;
    }
}
