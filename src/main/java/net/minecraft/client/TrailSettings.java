package net.minecraft.client;

/**
 * 拖尾渲染参数（已定死；开关在 ArrowSettings.trailEnabled）。
 */
public final class TrailSettings {
    /** 记录多少个位置点。 */
    public static final int POINTS = 16;
    /** 相邻点最小间距（格）。 */
    public static final float STEP = 0.04F;
    /** 线宽（格）。 */
    public static final float WIDTH = 0.035F;
    /** 头部透明度 0~255。 */
    public static final int ALPHA_NEAR = 235;
    /** 尾部透明度 0~255。 */
    public static final int ALPHA_FAR = 20;
    /** 尾部宽度系数 0~1（1 表示不收缩）。 */
    public static final float TAPER = 0.20F;

    private TrailSettings() {
    }
}
