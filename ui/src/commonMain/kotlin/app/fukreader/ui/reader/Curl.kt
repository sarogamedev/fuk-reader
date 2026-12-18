package app.fukreader.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val TAU2 = PI.toFloat()

/** How much of [sheet] lies beyond the fold, 0..1. For tests. */
fun foldedShare(sheet: Rect, pose: CurlPose, steps: Int = 120): Float {
    var n = 0
    for (i in 0 until steps) for (j in 0 until steps) {
        val p = Offset(sheet.left + sheet.width * (i + .5f) / steps, sheet.top + sheet.height * (j + .5f) / steps) - pose.axis
        if (p.x * pose.dir.x + p.y * pose.dir.y > 0) n++
    }
    return n / (steps * steps).toFloat()
}

/**
 * Works out the fold for a sheet grabbed at [grab] on its free edge and now held at [finger].
 * The finger keeps hold of the same spot on the paper, and the paper never tears off the spine.
 */
fun curlPose(sheet: Rect, grab: Offset, finger: Offset): CurlPose {
    val f = tether(sheet, grab, finger)
    val pull = grab - f
    val distance = pull.getDistance()
    if (distance < .5f) return CurlPose(Offset(sheet.right + sheet.width, sheet.top), Offset(1f, 0f), 0f)
    // Paper can't fold a large corner over from a short pull: the shorter the pull, the closer the fold stays to upright.
    // Without this a page let go at an angle keeps a corner folded until its very last frame, then snaps flat.
    val steepest = atan(distance / (sheet.width * .12f))
    val angle = atan2(pull.y, pull.x).coerceIn(-steepest, steepest)
    val dir = Offset(cos(angle), sin(angle))
    val left = (f.x - (2 * sheet.left - sheet.right)).coerceAtLeast(0f) // how far from lying flat on the other side
    val radius = min(min(sheet.width * .115f, distance / TAU2), left * .24f)
    val x = (TAU2 * radius - distance) / 2
    return CurlPose(f - dir * x, dir, radius)
}

/** Paper doesn't stretch: no point may move further from the spine's corners than it was. */
private fun tether(sheet: Rect, grab: Offset, finger: Offset): Offset {
    var f = finger
    repeat(3) {
        for (corner in arrayOf(sheet.topLeft, sheet.bottomLeft)) {
            val reach = (grab - corner).getDistance(); val v = f - corner; val d = v.getDistance()
            if (d > reach && d > 0f) f = corner + v * (reach / d)
        }
    }
    return f
}

/**
 * SkSL and AGSL share this source. For every pixel it finds which layer of the rolled paper is on top:
 * the sheet's back, its rising front, or the page underneath, and lights it.
 */
internal val CURL_SOURCE = buildString {
    val names = listOf("curA", "curB", "nxtA", "nxtB")
    names.forEach { append("uniform shader $it;\nuniform float4 r_$it;\nuniform float2 s_$it;\n") }
    append(
        """
uniform float4 sheet;
uniform float2 axis;
uniform float2 dir;
uniform float radius;
uniform float twoSided;
uniform float mirrored;
uniform float spine;
uniform float width;
uniform float2 base;
""",
    )
    names.forEach {
        append(
            """
half4 t_$it(float2 p) {
    if (r_$it.z <= r_$it.x) return half4(0);
    float2 uv = (p - r_$it.xy) / (r_$it.zw - r_$it.xy);
    if (uv.x < 0 || uv.y < 0 || uv.x >= 1 || uv.y >= 1) return half4(0);
    return $it.eval(uv * s_$it);
}
""",
        )
    }
    append(
        """
float2 real(float2 p) { return mirrored > 0.5 ? float2(width - p.x, p.y) : p; }
half4 over(half4 a, half4 b) { return a + b * (1 - a.a); }
half4 cur(float2 p) { float2 q = real(p); return over(t_curA(q), t_curB(q)); }
half4 nxt(float2 p) { float2 q = real(p); return over(t_nxtA(q), t_nxtB(q)); }
half4 dim(half4 c, float k) { return half4(c.rgb * half(k), c.a); }
// A shadow falls on whatever is below, even if that was drawn earlier.
half4 shade(half4 c, float k) { return half4(c.rgb * half(k), half(1.0 - k) + c.a * half(k)); }

float box(float2 p, float4 r) {
    float2 c = (r.xy + r.zw) * 0.5;
    float2 d = abs(p - c) - (r.zw - r.xy) * 0.5;
    return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0);
}

// Shading into the binding of a two-page spread.
float valley(float px) {
    if (spine < 0.5) return 1.0;
    float g = abs(px - sheet.x) / (sheet.z - sheet.x);
    return 1.0 - 0.30 * exp(-g / 0.018) - 0.10 * exp(-g / 0.07);
}

half4 main(float2 frag) {
    const float PI = 3.14159265;
    float2 p = mirrored > 0.5 ? float2(width - frag.x, frag.y) : frag;
    float x = dot(p - axis, dir);
    float r = max(radius, 0.001);
    float w = sheet.z - sheet.x;

    // 1. What lies flat here: the sheet before the fold, the uncovered page after it.
    half4 col;
    bool beyond = x > 0 && p.x >= sheet.x;
    if (!beyond) {
        col = cur(p);
        if (p.x < sheet.x && (twoSided < 0.5 || base.x < 0.5)) col = half4(0);
        // Areas the old page did not cover.
        if (col.a < 0.5 && p.x >= sheet.x) col = nxt(p) * half(smoothstep(sheet.z, sheet.x, axis.x) * base.y);
    } else {
        col = nxt(p) * half(base.y);
        float gone = max(x - r, 0.0);
        float lift = clamp(r / (w * 0.05), 0.0, 1.0);
        col = shade(col, 1.0 - lift * (0.52 * exp(-gone / (w * 0.028)) + 0.20 * exp(-gone / (w * 0.14))));
    }

    col = dim(col, valley(p.x));

    // 2. The front of the sheet, climbing the roll.
    if (x > 0 && x < r) {
        float a = asin(x / r);
        float2 q = p + dir * (r * a - x);
        float d = box(q, sheet);
        if (d < 0.5) {
            half4 c = cur(q);
            float k = a / (PI * 0.5);
            c = dim(c, (1.0 - 0.34 * k * k) * valley(q.x));
            col = mix(col, over(c, col), half(clamp(0.5 - d, 0.0, 1.0)));
        }
    }

    // 3. The back of the sheet, over the top and lying down again.
    if (x < r) {
        float a = x > 0 ? asin(x / r) : 0.0;
        float2 q = x > 0 ? p + dir * (r * (PI - a) - x) : p + dir * (PI * r - 2.0 * x);
        float d = box(q, sheet);
        if (d < 0.5) {
            half4 c;
            if (twoSided > 0.5) {
                c = nxt(float2(2.0 * sheet.x - q.x, q.y));
                if (c.a < 0.5) c = half4(0.957, 0.945, 0.918, 1);
            } else {
                // Thin paper: the ink on the other side shows through.
                c = cur(q);
                c = half4(mix(half3(0.957, 0.945, 0.918), c.rgb, 0.17), c.a);
            }
            float light;
            if (x > 0) {
                float k = a / (PI * 0.5);                 // 0 at the crest, 1 at the outer edge
                light = 1.0 - 0.10 * (1.0 - smoothstep(0.0, 0.42, k)) - 0.44 * k * k * k * k;
                light += 0.09 * smoothstep(0.05, 0.45, k) * (1.0 - smoothstep(0.45, 0.80, k));
            } else {
                light = 1.0 - 0.10 * exp(x / (r * 1.6));  // a soft valley where it flattens out
            }
            c = dim(c, light * valley(q.x));              // the binding belongs to the paper, not the screen
            col = mix(col, over(c, col), half(clamp(0.5 - d, 0.0, 1.0)));
        } else {
            // Its shadow on whatever is below.
            float h = clamp(r / (w * 0.05), 0.0, 1.0);
            col = shade(col, 1.0 - h * 0.42 * exp(-d / (w * 0.030)));
        }
    }
    return col;
}
""",
    )
}
