#version 150
uniform sampler2D SceneDepth;
uniform vec4 ColorModulator;
uniform vec2 ViewportSize;
uniform float Xray;
uniform float DepthBias;
uniform float DepthPass;
uniform vec4 PointDepth;
in vec4 vertexColor;
flat in vec2 depthAnchor;
in float elementDepth;
out vec4 fragColor;

float pointDepth(vec2 uv) {
    ivec2 limit = textureSize(SceneDepth, 0) - 1;
    ivec2 pixel = ivec2(floor(uv * ViewportSize - 0.5));
    ivec2 lower = clamp(pixel, ivec2(0), limit);
    ivec2 upper = clamp(pixel + 1, ivec2(0), limit);
    return max(max(texelFetch(SceneDepth, lower, 0).r, texelFetch(SceneDepth, ivec2(upper.x, lower.y), 0).r),
               max(texelFetch(SceneDepth, ivec2(lower.x, upper.y), 0).r, texelFetch(SceneDepth, upper, 0).r));
}

void main() {
    if (DepthPass > 0.5) { fragColor = vec4(0.0); return; }
    bool point = depthAnchor.x >= 0.0;
    float scene = point ? pointDepth(depthAnchor) : texture(SceneDepth, gl_FragCoord.xy / ViewportSize).r;
    float visibility = elementDepth <= scene + DepthBias ? 1.0 : 0.0;
    if (point && PointDepth.x < 0.0 && elementDepth > scene) {
        // Keep contact points readable and fade markers smoothly behind a nearby surface.
        float pointDistance = 1.0 / (PointDepth.x * elementDepth + PointDepth.y);
        float surfaceDistance = 1.0 / (PointDepth.x * scene + PointDepth.y);
        visibility = 1.0 - smoothstep(PointDepth.z, PointDepth.w, pointDistance - surfaceDistance);
    }
    vec4 color = vertexColor * ColorModulator;
    color.a *= Xray > 0.5 ? mix(0.28, 1.0, visibility) : visibility;
    if (color.a < 0.001) discard;
    fragColor = color;
}
