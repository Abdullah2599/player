//!HOOK OUTPUT
//!BIND HOOKED
//!DESC DCP monitor look: whites x1.18, contrast 1.15
vec4 hook() {
    vec4 c = HOOKED_tex(HOOKED_pos);
    // Same as DCI_WHITE_GAIN and DCI_CONTRAST in core/tonemap_engine.py,
    // rewritten for an already gamma 2.2 encoded picture.
    float lift = pow(1.18, 1.15 / 2.2);
    c.rgb = clamp(lift * pow(max(c.rgb, vec3(0.0)), vec3(1.15)), 0.0, 1.0);
    return c;
}
