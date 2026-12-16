package net.minecraft.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;

/**
 * 指针拖尾：把最近若干位置连成一条面向相机的细线（ribbon）。
 */
public final class ArrowTrails {
    private static final Map<Integer, ArrayDeque<Vec3>> TRAILS = new HashMap<>();

    private ArrowTrails() {
    }

    /** 记录一个位置点（移动足够远才记）。 */
    public static void update(int id, Vec3 pos) {
        if (pos == null || !ArrowSettings.trailEnabled) {
            return;
        }

        ArrayDeque<Vec3> trail = TRAILS.computeIfAbsent(id, k -> new ArrayDeque<>());
        Vec3 last = trail.peekLast();
        double step = TrailSettings.STEP;
        if (last == null || last.distanceToSqr(pos) > step * step) {
            trail.addLast(pos);
            int max = Math.max(2, TrailSettings.POINTS);
            while (trail.size() > max) {
                trail.removeFirst();
            }
        }
    }

    /** 画细线拖尾：从尾到头，颜色跟随箭头，宽度/透明度按参数渐变。 */
    public static void render(MultiBufferSource.BufferSource buffers, Matrix4f matrix,
                              Camera camera, int id, int color) {
        if (!ArrowSettings.trailEnabled) {
            return;
        }

        ArrayDeque<Vec3> trail = TRAILS.get(id);
        if (trail == null || trail.size() < 2) {
            return;
        }

        Identifier tex = net.minecraft.client.tools.CursorArrowTexture.getFlatSolid(
                Minecraft.getInstance(), color);
        if (tex == null) {
            return;
        }

        Vec3[] pts = trail.toArray(new Vec3[0]);
        Vec3 camRight = toVec(camera.leftVector()).scale(-1.0);
        Vec3 camPos = camera.position();

        VertexConsumer consumer = buffers.getBuffer(RenderTypes.textPolygonOffset(tex));
        int n = pts.length;

        for (int i = 0; i < n - 1; i++) {
            Vec3 p0raw = pts[i];
            Vec3 p1raw = pts[i + 1];

            Vec3 dir = p1raw.subtract(p0raw);
            if (dir.lengthSqr() < 1.0E-9) {
                continue;
            }
            dir = dir.normalize();

            // 相机平面内、垂直于线段方向的单位向量
            Vec3 perp = camRight.subtract(dir.scale(camRight.dot(dir)));
            if (perp.lengthSqr() < 1.0E-9) {
                continue;
            }
            perp = perp.normalize();

            float t0 = i / (float)(n - 1);       // 0=尾
            float t1 = (i + 1) / (float)(n - 1); // 1=头

            float w0 = widthAt(t0);
            float w1 = widthAt(t1);
            int a0 = alphaAt(t0);
            int a1 = alphaAt(t1);

            Vec3 p0 = p0raw.subtract(camPos);
            Vec3 p1 = p1raw.subtract(camPos);

            Vec3 l0 = p0.add(perp.scale(w0));
            Vec3 r0 = p0.subtract(perp.scale(w0));
            Vec3 l1 = p1.add(perp.scale(w1));
            Vec3 r1 = p1.subtract(perp.scale(w1));

            vertex(consumer, matrix, l0, 0.0F, 0.0F, a0);
            vertex(consumer, matrix, r0, 0.0F, 1.0F, a0);
            vertex(consumer, matrix, r1, 1.0F, 1.0F, a1);
            vertex(consumer, matrix, l1, 1.0F, 0.0F, a1);
        }

        buffers.endBatch(RenderTypes.textPolygonOffset(tex));
    }

    private static float widthAt(float t) {
        float taper = Math.max(0.0F, Math.min(1.0F, TrailSettings.TAPER));
        return TrailSettings.WIDTH * (taper + (1.0F - taper) * t);
    }

    private static int alphaAt(float t) {
        int near = TrailSettings.ALPHA_NEAR;
        int far = TrailSettings.ALPHA_FAR;
        return (int)(far + (near - far) * t);
    }

    public static void clear(int id) {
        TRAILS.remove(id);
    }

    public static void clearAll() {
        TRAILS.clear();
    }

    private static void vertex(VertexConsumer consumer, Matrix4f matrix, Vec3 p, float u, float v, int alpha) {
        consumer.addVertex(matrix, (float)p.x, (float)p.y, (float)p.z)
                .setColor(255, 255, 255, Math.max(0, Math.min(255, alpha)))
                .setUv(u, v)
                .setLight(LightTexture.FULL_BRIGHT);
    }

    private static Vec3 toVec(Vector3fc vector) {
        return new Vec3(vector.x(), vector.y(), vector.z());
    }
}
