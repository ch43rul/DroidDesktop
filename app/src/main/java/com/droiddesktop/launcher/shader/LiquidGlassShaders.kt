package com.droiddesktop.launcher.shader

/**
 * Strictly typed Android 13+ (API 33-35) AGSL (SkSL) shader sources for DroidDesktop's
 * Liquid Glass optical compositor, Genie funnel transitions, and interactive mesh wallpaper.
 *
 * All shaders follow strict SkSL constraints:
 * - No GLSL-only types/functions (`vec2`, `texture2D`, `gl_FragCoord`, etc.).
 * - Explicit float literals (`.0`) everywhere to prevent implicit int-to-float errors.
 * - Safe division-by-zero, `sqrt`, `pow`, and `normalize` guards across Adreno/Mali/Tensor GPUs.
 * - Output colors are premultiplied `half4` matching HWUI compositing expectations.
 */
object LiquidGlassShaders {

    const val KEY_REFRACTION_7BAND = "liquid_glass_refraction_7band"
    const val KEY_REFRACTION_3BAND = "liquid_glass_refraction_3band"
    const val KEY_FRESNEL_SPECULAR = "liquid_glass_fresnel_specular"
    const val KEY_PRESS_RIPPLE = "liquid_glass_press_ripple"
    const val KEY_GENIE_WARP = "liquid_glass_genie_warp"
    const val KEY_LIQUID_MESH = "liquid_glass_mesh_wallpaper"

    /**
     * Shared signed-distance-field and optical geometry helpers embedded into AGSL sources.
     * `radii` order is `(topLeft, topRight, bottomRight, bottomLeft)` in pixels.
     */
    private const val SDF_HELPERS_AGSL = """
        float cornerRadiusAt(float2 p, float4 radii) {
            float2 pick = (p.y > 0.0) ? float2(radii.z, radii.w) : float2(radii.y, radii.x);
            return (p.x > 0.0) ? pick.x : pick.y;
        }

        float sdRoundRect(float2 p, float2 halfSize, float4 radii) {
            float r = min(cornerRadiusAt(p, radii), min(halfSize.x, halfSize.y));
            float2 q = abs(p) - halfSize + float2(r, r);
            return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
        }

        float2 gradSdRoundRect(float2 p, float2 halfSize, float4 radii) {
            float eps = 0.75;
            float dx = sdRoundRect(p + float2(eps, 0.0), halfSize, radii)
                     - sdRoundRect(p - float2(eps, 0.0), halfSize, radii);
            float dy = sdRoundRect(p + float2(0.0, eps), halfSize, radii)
                     - sdRoundRect(p - float2(0.0, eps), halfSize, radii);
            float2 g = float2(dx, dy);
            return g / max(length(g), 0.0001);
        }

        float arcLift(float x) {
            float c = clamp(x, -1.0, 1.0);
            return 1.0 - sqrt(max(1.0 - c * c, 0.0));
        }

        float2 clampSampleCoord(float2 coord, float2 res) {
            float2 maxC = max(res - float2(0.5, 0.5), float2(0.5, 0.5));
            return clamp(coord, float2(0.5, 0.5), maxC);
        }

        float2 snellOffset(float2 grad, float rimFactor, float slope, float ior, float amount) {
            float3 nRaw = float3(grad.x * slope, grad.y * slope, 1.0);
            float3 n3 = nRaw / max(length(nRaw), 0.0001);
            float3 inc = float3(0.0, 0.0, -1.0);
            float eta = 1.0 / max(ior, 1.05);
            float cosI = clamp(-dot(inc, n3), 0.0, 1.0);
            float sinT2 = eta * eta * max(1.0 - cosI * cosI, 0.0);
            float cosT = sqrt(max(1.0 - sinT2, 0.0));
            float3 refr = eta * inc + (eta * cosI - cosT) * n3;
            return refr.xy * amount * rimFactor;
        }

        float schlickRim(float cosTheta, float ior, float power) {
            float c = clamp(cosTheta, 0.0, 1.0);
            float r0 = (1.0 - ior) / max(1.0 + ior, 0.0001);
            r0 = r0 * r0;
            return clamp(r0 + (1.0 - r0) * pow(max(1.0 - c, 0.0001), max(power, 0.5)), 0.0, 1.0);
        }
    """

    /**
     * Ultra tier (7-band spectral chromatic dispersion):
     * Applies Snell's law convex lens bezel refraction across 7 spectral bands
     * (Red, Orange, Yellow, Green, Cyan, Blue, Purple) with energy-conserving weights,
     * Beer-Lambert translucent glass tint absorption, and tilt/cursor Fresnel edge shimmer.
     *
     * Uniforms:
     * - `content` (shader): underlying rounded panel surface layer.
     * - `uResolution` (float2): panel size in px.
     * - `uCornerRadii` (float4): `(topLeft, topRight, bottomRight, bottomLeft)` in px.
     * - `uRefractionHeight` (float): convex bezel depth in px.
     * - `uRefractionAmount` (float): maximum Snell displacement in px.
     * - `uChromaticAberration` (float): Cauchy-style spectral spread factor.
     * - `uIor` (float): base dielectric index of refraction (~1.52 for crown glass).
     * - `uTintColor` (float4): straight-alpha RGBA glass tint.
     * - `uTiltX`, `uTiltY` (float): normalized device tilt in `[-1, 1]`.
     * - `uCursorX`, `uCursorY` (float): local cursor coordinates in px.
     * - `uSpecularIntensity` (float): Fresnel rim reflection intensity.
     * - `uFresnelPower` (float): Schlick Fresnel exponent.
     */
    const val REFRACTION_DISPERSION_7BAND_AGSL: String = """
        uniform shader content;
        uniform float2 uResolution;
        uniform float4 uCornerRadii;
        uniform float uRefractionHeight;
        uniform float uRefractionAmount;
        uniform float uChromaticAberration;
        uniform float uIor;
        uniform float4 uTintColor;
        uniform float uTiltX;
        uniform float uTiltY;
        uniform float uCursorX;
        uniform float uCursorY;
        uniform float uSpecularIntensity;
        uniform float uFresnelPower;
    """ + SDF_HELPERS_AGSL + """
        half4 main(float2 coord) {
            float2 safeRes = max(uResolution, float2(1.0, 1.0));
            float2 halfSize = safeRes * 0.5;
            float2 p = coord - halfSize;

            float sd = sdRoundRect(p, halfSize, uCornerRadii);
            float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
            if (mask <= 0.0005) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float bezel = max(uRefractionHeight, 1.0);
            float depth = clamp(-sd / bezel, 0.0, 1.0);
            float bevelT = 1.0 - depth;
            float rimFactor = bevelT * bevelT;
            float lift = arcLift(bevelT);
            float slope = mix(0.0, 1.85, lift) * rimFactor;

            float2 grad = gradSdRoundRect(p, halfSize, uCornerRadii);
            float spread = max(uChromaticAberration, 0.0) * 0.30;

            float2 o0 = snellOffset(grad, rimFactor, slope, uIor - 1.00 * spread, uRefractionAmount);
            float2 o1 = snellOffset(grad, rimFactor, slope, uIor - 0.66 * spread, uRefractionAmount);
            float2 o2 = snellOffset(grad, rimFactor, slope, uIor - 0.33 * spread, uRefractionAmount);
            float2 o3 = snellOffset(grad, rimFactor, slope, uIor,                  uRefractionAmount);
            float2 o4 = snellOffset(grad, rimFactor, slope, uIor + 0.33 * spread, uRefractionAmount);
            float2 o5 = snellOffset(grad, rimFactor, slope, uIor + 0.66 * spread, uRefractionAmount);
            float2 o6 = snellOffset(grad, rimFactor, slope, uIor + 1.00 * spread, uRefractionAmount);

            half4 s0 = content.eval(clampSampleCoord(coord + o0, safeRes));
            half4 s1 = content.eval(clampSampleCoord(coord + o1, safeRes));
            half4 s2 = content.eval(clampSampleCoord(coord + o2, safeRes));
            half4 s3 = content.eval(clampSampleCoord(coord + o3, safeRes));
            half4 s4 = content.eval(clampSampleCoord(coord + o4, safeRes));
            half4 s5 = content.eval(clampSampleCoord(coord + o5, safeRes));
            half4 s6 = content.eval(clampSampleCoord(coord + o6, safeRes));

            // 7-band spectral weights (Red, Orange, Yellow, Green, Cyan, Blue, Purple)
            // summing strictly to (3.0, 3.0, 3.0) for zero color shift on flat neutral surfaces.
            float3 rgb = float3(s0.rgb) * float3(1.00, 0.08, 0.00)
                       + float3(s1.rgb) * float3(0.90, 0.42, 0.00)
                       + float3(s2.rgb) * float3(0.60, 0.73, 0.04)
                       + float3(s3.rgb) * float3(0.05, 0.90, 0.25)
                       + float3(s4.rgb) * float3(0.00, 0.65, 0.85)
                       + float3(s5.rgb) * float3(0.05, 0.22, 0.98)
                       + float3(s6.rgb) * float3(0.40, 0.00, 0.88);
            rgb = rgb * (1.0 / 3.0);

            float alpha = (float(s0.a) + float(s1.a) + float(s2.a) + float(s3.a)
                         + float(s4.a) + float(s5.a) + float(s6.a)) * (1.0 / 7.0);

            // Subtle unpremultiply-safe Beer-Lambert absorption for thick glass edges.
            float thickness = 0.28 + 0.72 * rimFactor;
            float3 absorbCoeff = float3(0.58, 0.26, 0.09);
            float3 transmittance = exp(-absorbCoeff * uTintColor.a * thickness * 1.55);
            rgb = rgb * transmittance;

            // Blend tinted glass volume while preserving premultiplied alpha.
            float tintMix = clamp(uTintColor.a * (0.42 + 0.36 * rimFactor), 0.0, 0.90);
            float outAlpha = clamp(max(alpha, uTintColor.a * 0.88), 0.0, 1.0);
            float3 tintedRgb = mix(rgb, uTintColor.rgb * outAlpha, tintMix);

            // Subtle internal prism shimmer right along the convex lip.
            float prismEdge = exp(-abs(sd + 1.5) * 0.55) * rimFactor;
            float2 lightRaw = float2(uTiltX * 0.85 - 0.35, uTiltY * 0.85 - 0.65);
            float2 lightDir = lightRaw / max(length(lightRaw), 0.0001);
            float dirDot = clamp(dot(grad, lightDir) * 0.5 + 0.5, 0.0, 1.0);

            float2 cursorDelta = float2(uCursorX, uCursorY) - coord;
            float cursorDist = length(cursorDelta);
            float spot = exp(-cursorDist * cursorDist / max(min(safeRes.x, safeRes.y) * 90.0, 6000.0));

            float cosTheta = clamp(1.0 - bevelT * 0.92, 0.0, 1.0);
            float fresnel = schlickRim(cosTheta, uIor, uFresnelPower);
            float3 prismColor = mix(float3(0.45, 0.91, 1.00), float3(0.70, 0.55, 1.00), dirDot);
            float specBoost = (fresnel * (0.35 + 0.65 * dirDot) + spot * 0.45) * uSpecularIntensity;
            float edgeGlow = prismEdge * specBoost * 0.42;

            float3 finalRgb = tintedRgb + prismColor * edgeGlow * mask;
            float finalAlpha = clamp(outAlpha + edgeGlow * 0.55, 0.0, 1.0) * mask;
            finalRgb = clamp(finalRgb * mask, float3(0.0, 0.0, 0.0), float3(finalAlpha, finalAlpha, finalAlpha));

            return half4(half3(finalRgb), half(finalAlpha));
        }
    """

    /**
     * Balanced tier (3-band RGB chromatic dispersion):
     * Same SDF geometry, Snell's law bezel refraction, and Beer-Lambert tint with fast 3-tap
     * Red/Green/Blue dispersion for smooth 60fps performance.
     * Shares the exact same uniform contract as [REFRACTION_DISPERSION_7BAND_AGSL].
     */
    const val REFRACTION_DISPERSION_3BAND_AGSL: String = """
        uniform shader content;
        uniform float2 uResolution;
        uniform float4 uCornerRadii;
        uniform float uRefractionHeight;
        uniform float uRefractionAmount;
        uniform float uChromaticAberration;
        uniform float uIor;
        uniform float4 uTintColor;
        uniform float uTiltX;
        uniform float uTiltY;
        uniform float uCursorX;
        uniform float uCursorY;
        uniform float uSpecularIntensity;
        uniform float uFresnelPower;
    """ + SDF_HELPERS_AGSL + """
        half4 main(float2 coord) {
            float2 safeRes = max(uResolution, float2(1.0, 1.0));
            float2 halfSize = safeRes * 0.5;
            float2 p = coord - halfSize;

            float sd = sdRoundRect(p, halfSize, uCornerRadii);
            float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
            if (mask <= 0.0005) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float bezel = max(uRefractionHeight, 1.0);
            float depth = clamp(-sd / bezel, 0.0, 1.0);
            float bevelT = 1.0 - depth;
            float rimFactor = bevelT * bevelT;
            float lift = arcLift(bevelT);
            float slope = mix(0.0, 1.70, lift) * rimFactor;

            float2 grad = gradSdRoundRect(p, halfSize, uCornerRadii);
            float spread = max(uChromaticAberration, 0.0) * 0.28;

            float2 oR = snellOffset(grad, rimFactor, slope, uIor - spread, uRefractionAmount);
            float2 oG = snellOffset(grad, rimFactor, slope, uIor,          uRefractionAmount);
            float2 oB = snellOffset(grad, rimFactor, slope, uIor + spread, uRefractionAmount);

            half4 sR = content.eval(clampSampleCoord(coord + oR, safeRes));
            half4 sG = content.eval(clampSampleCoord(coord + oG, safeRes));
            half4 sB = content.eval(clampSampleCoord(coord + oB, safeRes));

            float3 rgb = float3(float(sR.r), float(sG.g), float(sB.b));
            float alpha = (float(sR.a) + float(sG.a) + float(sB.a)) * (1.0 / 3.0);

            float thickness = 0.28 + 0.72 * rimFactor;
            float3 transmittance = exp(-float3(0.52, 0.24, 0.09) * uTintColor.a * thickness * 1.4);
            rgb = rgb * transmittance;

            float tintMix = clamp(uTintColor.a * (0.46 + 0.34 * rimFactor), 0.0, 0.92);
            float outAlpha = clamp(max(alpha, uTintColor.a * 0.90), 0.0, 1.0);
            float3 tintedRgb = mix(rgb, uTintColor.rgb * outAlpha, tintMix);

            float prismEdge = exp(-abs(sd + 1.4) * 0.62) * rimFactor;
            float2 lightRaw = float2(uTiltX * 0.8 - 0.35, uTiltY * 0.8 - 0.65);
            float2 lightDir = lightRaw / max(length(lightRaw), 0.0001);
            float dirDot = clamp(dot(grad, lightDir) * 0.5 + 0.5, 0.0, 1.0);

            float2 cursorDelta = float2(uCursorX, uCursorY) - coord;
            float cursorDist = length(cursorDelta);
            float spot = exp(-cursorDist * cursorDist / max(min(safeRes.x, safeRes.y) * 95.0, 6500.0));

            float cosTheta = clamp(1.0 - bevelT * 0.92, 0.0, 1.0);
            float fresnel = schlickRim(cosTheta, uIor, uFresnelPower);
            float3 rimTint = mix(float3(0.50, 0.88, 1.00), float3(0.68, 0.72, 1.00), dirDot);
            float edgeGlow = prismEdge * (fresnel * (0.35 + 0.65 * dirDot) + spot * 0.35) * uSpecularIntensity * 0.36;

            float3 finalRgb = tintedRgb + rimTint * edgeGlow * mask;
            float finalAlpha = clamp(outAlpha + edgeGlow * 0.5, 0.0, 1.0) * mask;
            finalRgb = clamp(finalRgb * mask, float3(0.0, 0.0, 0.0), float3(finalAlpha, finalAlpha, finalAlpha));

            return half4(half3(finalRgb), half(finalAlpha));
        }
    """

    /**
     * Live Schlick Fresnel rim reflection shader driven simultaneously by:
     * - Physical device tilt vector `(uTiltX, uTiltY)` from `SensorTiltTracker`.
     * - Live XFCE cursor proximity spotlight `(uCursorX, uCursorY)` from `LiquidGlassShaderEngine`.
     */
    const val FRESNEL_SPECULAR_AGSL: String = """
        uniform float2 uResolution;
        uniform float4 uCornerRadii;
        uniform float uTiltX;
        uniform float uTiltY;
        uniform float uCursorX;
        uniform float uCursorY;
        uniform float uFresnelPower;
        uniform float uSpecularIntensity;
        uniform float uIor;
        uniform float uRimWidth;
        uniform float uHasCursor;
    """ + SDF_HELPERS_AGSL + """
        half4 main(float2 coord) {
            float2 safeRes = max(uResolution, float2(1.0, 1.0));
            float2 halfSize = safeRes * 0.5;
            float2 p = coord - halfSize;

            float sd = sdRoundRect(p, halfSize, uCornerRadii);
            float insideMask = 1.0 - smoothstep(-0.5, 0.75, sd);
            if (insideMask <= 0.0005) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float rimW = max(uRimWidth, 1.0);
            float rimDist = abs(sd + rimW * 0.45);
            float rimBand = 1.0 - smoothstep(0.0, rimW, rimDist);
            float hairline = 1.0 - smoothstep(0.0, 1.35, abs(sd + 0.6));

            float2 grad = gradSdRoundRect(p, halfSize, uCornerRadii);
            float2 primaryRaw = float2(uTiltX * 1.15 - 0.30, uTiltY * 1.15 - 0.60);
            float2 primaryDir = primaryRaw / max(length(primaryRaw), 0.0001);
            float2 bounceDir = -primaryDir;

            // Directional specular reflection + opposite cool rim bounce.
            float ndl1 = max(dot(grad, primaryDir), 0.0);
            float ndl2 = max(dot(grad, bounceDir), 0.0);
            float spec1 = pow(max(ndl1, 0.0001), 3.0);
            float spec2 = pow(max(ndl2, 0.0001), 4.0) * 0.52;

            // Live cursor proximity spotlight along the glass edge.
            float cursorDist = length(coord - float2(uCursorX, uCursorY));
            float spotRadius = max(min(safeRes.x, safeRes.y) * 0.72, 90.0);
            float cursorSpot = exp(-(cursorDist * cursorDist) / max(spotRadius * spotRadius, 1.0)) * clamp(uHasCursor, 0.0, 1.0);
            float cursorSheen = cursorSpot * (0.28 + 0.72 * hairline);

            float cosTheta = clamp(-sd / max(rimW * 2.2, 2.0), 0.0, 1.0);
            float fresnel = schlickRim(cosTheta, uIor, uFresnelPower);

            float baseRim = (0.14 + 0.86 * fresnel) * hairline;
            float litRim = (spec1 * 0.90 + spec2 * 0.65) * rimBand + cursorSpot * rimBand * 0.85;
            float intensity = clamp((baseRim * 0.42 + litRim + cursorSheen * 0.55) * uSpecularIntensity, 0.0, 1.0);

            float3 keyColor = float3(0.92, 0.97, 1.00);
            float3 prismCyan = float3(0.45, 0.91, 1.00);
            float3 prismViolet = float3(0.65, 0.55, 0.98);
            float3 rimColor = mix(prismCyan, keyColor, clamp(spec1 + cursorSpot * 0.6, 0.0, 1.0));
            rimColor = mix(rimColor, prismViolet, clamp(spec2 * 0.85, 0.0, 0.55));

            // Soft interior cursor micro-glow right under the glass lip.
            float innerGloss = cursorSpot * 0.09 * uSpecularIntensity * insideMask;
            float outAlpha = clamp((intensity + innerGloss) * insideMask, 0.0, 1.0);
            float3 outRgb = (rimColor * intensity + prismCyan * innerGloss) * insideMask;
            outRgb = clamp(outRgb, float3(0.0, 0.0, 0.0), float3(outAlpha, outAlpha, outAlpha));

            return half4(half3(outRgb), half(outAlpha));
        }
    """

    /**
     * Damped elastic surface-tension wave propagating radially from `(uPressX, uPressY)`
     * over normalized progress `uProgress` in `[0.0, 1.0]`.
     */
    const val LIQUID_PRESS_RIPPLE_AGSL: String = """
        uniform shader content;
        uniform float2 uResolution;
        uniform float4 uCornerRadii;
        uniform float uPressX;
        uniform float uPressY;
        uniform float uProgress;
        uniform float uAmplitude;
    """ + SDF_HELPERS_AGSL + """
        half4 main(float2 coord) {
            float2 safeRes = max(uResolution, float2(1.0, 1.0));
            float2 halfSize = safeRes * 0.5;
            float sd = sdRoundRect(coord - halfSize, halfSize, uCornerRadii);
            float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
            if (mask <= 0.0005) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float p = clamp(uProgress, 0.0, 1.0);
            if (p <= 0.001 || p >= 0.999 || abs(uAmplitude) <= 0.001) {
                half4 baseSample = content.eval(clampSampleCoord(coord, safeRes));
                return half4(baseSample.rgb * half(mask), baseSample.a * half(mask));
            }

            float2 delta = coord - float2(uPressX, uPressY);
            float dist = length(delta);
            float2 dir = delta / max(dist, 0.0001);

            float maxRadius = max(length(safeRes) * 0.75, 64.0);
            float waveRadius = p * maxRadius;
            float ringDist = dist - waveRadius;

            float spatialEnvelope = exp(-ringDist * ringDist / max(900.0 + p * 3600.0, 1.0));
            float damping = (1.0 - p) * (1.0 - p) * exp(-dist / max(maxRadius * 1.15, 1.0));
            float harmonic = sin(ringDist * 0.145);
            float displacement = harmonic * spatialEnvelope * damping * uAmplitude;

            float2 displaced = clampSampleCoord(coord + dir * displacement, safeRes);
            half4 refracted = content.eval(displaced);

            // Specular meniscus crest traveling along the leading ripple edge.
            float crest = max(harmonic, 0.0) * spatialEnvelope * damping;
            float3 crestColor = float3(0.68, 0.94, 1.00) * crest * 0.28;
            float outAlpha = clamp((float(refracted.a) + crest * 0.18) * mask, 0.0, 1.0);
            float3 outRgb = clamp((float3(refracted.rgb) + crestColor) * mask,
                                  float3(0.0, 0.0, 0.0), float3(outAlpha, outAlpha, outAlpha));

            return half4(half3(outRgb), half(outAlpha));
        }
    """

    /**
     * Non-linear S-Bezier liquid Genie funnel warp shader narrowing window edges smoothly
     * toward taskbar icon anchor `(uTargetX, uTargetY)` with edge caustics and refraction shimmer.
     *
     * Uniforms:
     * - `content` (shader): glass window snapshot rendered inside the bounding layer.
     * - `uResolution` (float2): overlay/bounding layer dimensions in px.
     * - `uSourceRect` (float4): `(left, top, right, bottom)` in layer-local px.
     * - `uTargetX`, `uTargetY` (float): taskbar icon center in layer-local px.
     * - `uProgress` (float): `0.0` = full window, `1.0` = collapsed at target anchor.
     * - `uTime` (float): elapsed time in seconds for liquid shimmer wave.
     * - `uAccentColor` (float4): caustic edge tint (straight RGBA).
     */
    const val GENIE_WARP_AGSL: String = """
        uniform shader content;
        uniform float2 uResolution;
        uniform float4 uSourceRect;
        uniform float uTargetX;
        uniform float uTargetY;
        uniform float uProgress;
        uniform float uTime;
        uniform float4 uAccentColor;

        float2 clampGenieCoord(float2 coord, float2 res) {
            float2 maxC = max(res - float2(0.5, 0.5), float2(0.5, 0.5));
            return clamp(coord, float2(0.5, 0.5), maxC);
        }

        half4 main(float2 coord) {
            float2 safeRes = max(uResolution, float2(1.0, 1.0));
            float t = clamp(uProgress, 0.0, 1.0);
            if (t >= 0.999) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float srcLeft = uSourceRect.x;
            float srcTop = uSourceRect.y;
            float srcRight = max(uSourceRect.z, srcLeft + 1.0);
            float srcBottom = max(uSourceRect.w, srcTop + 1.0);
            float srcCenterX = (srcLeft + srcRight) * 0.5;

            float collapseTop = smoothstep(0.0, 1.0, clamp((t - 0.12) / 0.88, 0.0, 1.0));
            float collapseBot = smoothstep(0.0, 1.0, clamp(t / 0.88, 0.0, 1.0));
            float yTop = mix(srcTop, uTargetY, collapseTop);
            float yBot = mix(srcBottom, uTargetY, collapseBot);

            float signedSpan = yBot - yTop;
            float safeSpan = (signedSpan >= 0.0) ? max(signedSpan, 1.0) : min(signedSpan, -1.0);
            float v = (coord.y - yTop) / safeSpan;
            if (v < -0.02 || v > 1.02) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }
            float cv = clamp(v, 0.0, 1.0);

            float sCurve = cv * cv * (3.0 - 2.0 * cv);
            float funnelLead = smoothstep(0.0, 1.0, clamp(t * (0.55 + 0.65 * sCurve), 0.0, 1.0));
            float globalShrink = t * t;
            float edgeBlend = clamp(max(funnelLead * (0.35 + 0.65 * sCurve), globalShrink), 0.0, 1.0);

            float halfTargetW = 6.0 * (1.0 - t);
            float targetLeft = uTargetX - halfTargetW;
            float targetRight = uTargetX + halfTargetW;
            float neckWave = sin(cv * 3.14159265) * sin(t * 3.14159265) * 14.0;
            float bias = clamp(uTargetX - srcCenterX, -1.0, 1.0) * 0.08;

            float sliceLeft = mix(srcLeft, targetLeft, edgeBlend) + neckWave * bias;
            float sliceRight = mix(srcRight, targetRight, edgeBlend) + neckWave * bias;
            float realLeft = min(sliceLeft, sliceRight);
            float realRight = max(sliceLeft, sliceRight);
            float sliceW = max(realRight - realLeft, 1.0);

            float u = (coord.x - realLeft) / sliceW;
            if (u < -0.04 || u > 1.04) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            float edgePxX = min(coord.x - realLeft, realRight - coord.x);
            float edgePxY = min(abs(coord.y - yTop), abs(yBot - coord.y));
            float maskX = smoothstep(-0.75, 1.25, edgePxX);
            float maskY = smoothstep(-0.75, 1.25, edgePxY);
            float mask = maskX * maskY * (1.0 - smoothstep(0.90, 1.0, t));
            if (mask <= 0.0005) {
                return half4(0.0, 0.0, 0.0, 0.0);
            }

            // Liquid refraction shimmer flowing down the pinched funnel meniscus.
            float shimmerEnv = sin(t * 3.14159265);
            float shimmerWave = sin(cv * 16.0 - uTime * 9.5 + u * 5.0) * shimmerEnv;
            float cu = clamp(u, 0.0, 1.0);
            float sampleX = mix(srcLeft, srcRight, cu) + shimmerWave * 3.2;
            float sampleY = mix(srcTop, srcBottom, cv) + shimmerWave * 1.4;
            half4 baseSample = content.eval(clampGenieCoord(float2(sampleX, sampleY), safeRes));

            // Spectral edge caustics brightening along the narrow waist of the funnel.
            float edgeDist = min(cu, 1.0 - cu);
            float rimGlow = exp(-edgeDist * 14.0) * (0.35 + 0.65 * shimmerEnv);
            float waistGlow = sin(cv * 3.14159265) * shimmerEnv;
            float3 prismTint = mix(uAccentColor.rgb, float3(0.72, 0.56, 1.00), cv);
            float caustic = (rimGlow * 0.85 + waistGlow * 0.16) * (0.55 + 0.45 * shimmerWave);
            float causticClamped = max(caustic, 0.0);

            float outAlpha = clamp((float(baseSample.a) + causticClamped * 0.52) * mask, 0.0, 1.0);
            float3 outRgb = (float3(baseSample.rgb) + prismTint * causticClamped * 0.78) * mask;
            outRgb = clamp(outRgb, float3(0.0, 0.0, 0.0), float3(outAlpha, outAlpha, outAlpha));

            return half4(half3(outRgb), half(outAlpha));
        }
    """

    /**
     * Domain-warped nocturnal liquid glass mesh wallpaper reacting subtly to live cursor
     * coordinates `(uCursorX, uCursorY)`, device tilt `(uTiltX, uTiltY)`, and `uTime`.
     * Tuned for deep obsidian contrast matching `GlassPalette` so desktop icons and text stay crisp.
     */
    const val LIQUID_MESH_WALLPAPER_AGSL: String = """
        uniform float2 uResolution;
        uniform float uTime;
        uniform float uCursorX;
        uniform float uCursorY;
        uniform float uTiltX;
        uniform float uTiltY;

        float hash21(float2 p) {
            p = fract(p * float2(123.34, 456.21));
            p = p + dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        float valueNoise(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);
            float2 u = f * f * (3.0 - 2.0 * f);
            float a = hash21(i);
            float b = hash21(i + float2(1.0, 0.0));
            float c = hash21(i + float2(0.0, 1.0));
            float d = hash21(i + float2(1.0, 1.0));
            return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }

        float fbm3(float2 p) {
            float sum = 0.0;
            float amp = 0.52;
            sum = sum + amp * valueNoise(p);
            p = p * 2.03 + float2(17.1, 31.7);
            amp = amp * 0.5;
            sum = sum + amp * valueNoise(p);
            p = p * 2.01 + float2(-11.4, 19.3);
            amp = amp * 0.5;
            sum = sum + amp * valueNoise(p);
            return sum;
        }

        half4 main(float2 coord) {
            float2 safeRes = max(uResolution, float2(1.0, 1.0));
            float aspect = safeRes.x / safeRes.y;
            float2 uv = coord / safeRes;
            float2 p = (uv - float2(0.5, 0.5)) * float2(aspect, 1.0);

            float t = uTime * 0.14;
            float2 tiltShift = float2(clamp(uTiltX, -1.0, 1.0), clamp(uTiltY, -1.0, 1.0)) * 0.08;
            float2 cursorUv = clamp(float2(uCursorX, uCursorY) / safeRes, float2(0.0, 0.0), float2(1.0, 1.0));
            float2 cursorP = (cursorUv - float2(0.5, 0.5)) * float2(aspect, 1.0);

            float2 q = p + tiltShift;
            float warpA = fbm3(q * 1.65 + float2(t * 0.72, -t * 0.45));
            float warpB = fbm3(q * 1.95 + float2(-t * 0.58, t * 0.63) + float2(warpA * 1.15, -warpA * 0.85));

            // Liquid ribbon caustic folds.
            float2 folded = q + float2(warpA - 0.5, warpB - 0.5) * 0.92;
            float ribbon1 = 0.5 + 0.5 * sin(folded.x * 4.4 + folded.y * 2.7 + t * 2.2);
            float ribbon2 = 0.5 + 0.5 * cos(folded.y * 5.2 - folded.x * 3.1 - t * 1.7 + warpA * 2.4);
            float causticRidge = pow(max(1.0 - abs(sin((folded.x * 2.8 + folded.y * 2.1 + warpB * 2.1 - t * 0.95) * 1.5)), 0.0001), 6.0);

            // Cursor proximity gravitational lens glow.
            float cDist = length(p - cursorP);
            float cursorHalo = exp(-cDist * cDist * 5.2);

            // Deep Obsidian GlassPalette gradient field.
            float3 deepObsidian = float3(0.027, 0.047, 0.090);
            float3 midnightIndigo = float3(0.055, 0.098, 0.196);
            float3 prismCyan = float3(0.447, 0.910, 1.000);
            float3 prismBlue = float3(0.478, 0.655, 1.000);
            float3 prismViolet = float3(0.655, 0.545, 0.980);
            float3 prismEmerald = float3(0.361, 0.949, 0.722);

            float3 col = mix(deepObsidian, midnightIndigo, clamp(warpA * 0.92 + (1.0 - uv.y) * 0.35, 0.0, 1.0));
            col = col + prismBlue * smoothstep(0.32, 0.92, ribbon1) * 0.24;
            col = col + prismViolet * smoothstep(0.38, 0.95, ribbon2) * 0.22;
            col = col + prismCyan * causticRidge * 0.28;
            col = col + prismEmerald * causticRidge * smoothstep(0.45, 0.98, warpB) * 0.09;

            // Subtle ambient orbs drifting beneath the glass plane.
            float2 orb1 = float2(sin(t * 0.85) * 0.42 * aspect, cos(t * 0.62) * 0.26) - tiltShift * 0.5;
            float2 orb2 = float2(cos(t * 0.68 + 2.1) * 0.38 * aspect, sin(t * 0.91 + 1.4) * 0.30) + tiltShift * 0.4;
            float glow1 = exp(-dot(p - orb1, p - orb1) * 2.6);
            float glow2 = exp(-dot(p - orb2, p - orb2) * 2.9);
            col = col + prismCyan * glow1 * 0.15;
            col = col + prismViolet * glow2 * 0.16;

            // Live cursor light caustic accent.
            col = col + mix(prismCyan, prismBlue, 0.42) * cursorHalo * 0.19;

            // Gentle outer vignette framing the floating taskbar and desktop grid.
            float vig = 1.0 - smoothstep(0.55, 1.45, length((uv - float2(0.5, 0.5)) * float2(1.15, 1.25)));
            col = col * (0.68 + 0.32 * vig);

            // Soft filmic tone curve keeping shadows velvety and preventing clipping.
            col = col / (col + float3(0.85, 0.85, 0.85)) * 1.42;
            col = clamp(col, float3(0.0, 0.0, 0.0), float3(1.0, 1.0, 1.0));

            return half4(half3(col), 1.0);
        }
    """
}
