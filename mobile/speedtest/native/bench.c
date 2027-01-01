/* Which decodes digital cinema's JPEG 2000 code-blocks faster, the player's CPU code or a Vulkan shader?
 * Code-block decoding is 85-90 % of the work of a picture, so the rest is left out on both sides. */
#include <pthread.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>
#include <vulkan/vulkan.h>
#include "libavcodec/jpeg2000t1fast.h"
#include "shaders.h"

typedef struct { uint32_t off, len, w, h; int32_t bpno; uint32_t band, passes; } Block;
typedef struct { uint32_t n, size; const Block *b; const uint8_t *data; } Frame;
static Frame frames[32]; static int nframes;
static void (*say)(const char *);
static void out(const char *f, ...) { char s[600]; va_list a; va_start(a, f); vsnprintf(s, sizeof s, f, a); va_end(a); say(s); }
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec * 1e-9; }

/* what the player leaves out: 0 nothing (2K), 1 the last six passes of the finest level (1.5K), 2 that level (1K) */
static uint32_t passes(const Block *b, int mode) {
    uint32_t p = b->passes & 0xffff; int top = b->passes >> 16;
    return !top || !mode ? p : mode == 2 || p < 6 ? 0 : p - 6;
}

static int load(const uint8_t *p, size_t size) {
    if (size < 8 || memcmp(p, "J2B1", 4)) return 0;
    nframes = FFMIN(*(const uint32_t *)(p + 4), 32); p += 8;
    for (int i = 0; i < nframes; i++) {
        Frame *f = &frames[i];
        f->n = ((const uint32_t *)p)[0]; f->size = ((const uint32_t *)p)[1];
        f->b = (const Block *)(p + 8); f->data = (const uint8_t *)(f->b + f->n);
        p = f->data + f->size;
    }
    return 1;
}

/* ------------------------------------------------------------------ CPU */

static void cpu_block(Jpeg2000T1Context *t, const Frame *f, const Block *b, int mode) {
    int n = passes(b, mode);
    t->stride = 34;
    memset(t->data, 0, 34 * b->h * sizeof(*t->data));
    if (!n) return;
    ff_mqc_initdec(&t->mqc, (uint8_t *)f->data + b->off, 0, 1);
    t1f_decode(t, b->w, b->h, b->bpno, b->band, n);
}

static struct { atomic_int next, done, stop; int mode; } cpu;
static void *cpu_thread(void *arg) { // whole pictures in parallel, as in the player
    Jpeg2000T1Context *t = malloc(sizeof(*t));
    while (!cpu.stop) {
        const Frame *f = &frames[cpu.next++ % nframes];
        for (uint32_t i = 0; i < f->n && !cpu.stop; i++) cpu_block(t, f, &f->b[i], cpu.mode);
        if (!cpu.stop) cpu.done++;
    }
    free(t); return NULL;
}
static void cpu_run(int mode, double secs, double *first, double *last) {
    pthread_t th[64]; int n = FFMIN(sysconf(_SC_NPROCESSORS_CONF), 64);
    cpu.next = cpu.done = cpu.stop = 0; cpu.mode = mode;
    for (int i = 0; i < n; i++) pthread_create(&th[i], NULL, cpu_thread, NULL);
    double w = FFMIN(5, secs / 2), t0 = now();
    usleep(w * 1e6); *first = cpu.done / (now() - t0);
    usleep((secs - 2 * w) * 1e6); int d = cpu.done; t0 = now();
    usleep(w * 1e6); *last = (cpu.done - d) / (now() - t0);
    cpu.stop = 1;
    for (int i = 0; i < n; i++) pthread_join(th[i], NULL);
}

/* --------------------------------------------------------------- Vulkan */

#define VK(x) do { VkResult r_ = (x); if (r_) { out("Vulkan error %d in %s", r_, #x); return 0; } } while (0)
typedef struct { VkBuffer b; VkDeviceMemory m; void *p; VkDeviceSize size; } Buf;
#define BATCH 4         // most pictures decoded together: one alone cannot fill a fast GPU
#define SLOTS (2 * BATCH)
#define MAXBLK 5120
static struct {
    VkInstance inst; VkPhysicalDevice phys; VkDevice dev; VkQueue q; uint32_t fam;
    VkPhysicalDeviceMemoryProperties mem;
    VkDescriptorSetLayout dsl; VkPipelineLayout pl; VkPipeline pipe[3]; VkCommandPool pool;
    Buf lut, back;
    struct { Buf blocks, data, px, flags; VkDescriptorSet ds; VkCommandBuffer cb; VkFence fence; int busy; } s[SLOTS];
} g;

static int buf(Buf *b, VkDeviceSize size, VkBufferUsageFlags use, VkMemoryPropertyFlags want, VkMemoryPropertyFlags need) {
    b->size = size;
    VK(vkCreateBuffer(g.dev, &(VkBufferCreateInfo){ VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size, .usage = use }, NULL, &b->b));
    VkMemoryRequirements r; vkGetBufferMemoryRequirements(g.dev, b->b, &r);
    int t = -1;
    for (int pass = 0; pass < 2 && t < 0; pass++)
        for (uint32_t i = 0; i < g.mem.memoryTypeCount && t < 0; i++) {
            VkMemoryPropertyFlags w = need | (pass ? 0 : want);
            if (r.memoryTypeBits >> i & 1 && (g.mem.memoryTypes[i].propertyFlags & w) == w) t = i;
        }
    if (t < 0) { out("No suitable GPU memory"); return 0; }
    VK(vkAllocateMemory(g.dev, &(VkMemoryAllocateInfo){ VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = r.size, .memoryTypeIndex = t }, NULL, &b->m));
    VK(vkBindBufferMemory(g.dev, b->b, b->m, 0));
    if (need & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) VK(vkMapMemory(g.dev, b->m, 0, VK_WHOLE_SIZE, 0, &b->p));
    return 1;
}

static int gpu_init(void) {
    VK(vkCreateInstance(&(VkInstanceCreateInfo){ VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &(VkApplicationInfo){ VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_0 } }, NULL, &g.inst));
    uint32_t n = 1; vkEnumeratePhysicalDevices(g.inst, &n, &g.phys);
    if (!n) { out("No Vulkan device"); return 0; }
    VkPhysicalDeviceProperties p; vkGetPhysicalDeviceProperties(g.phys, &p);
    out("GPU: %s, Vulkan %u.%u", p.deviceName, VK_API_VERSION_MAJOR(p.apiVersion), VK_API_VERSION_MINOR(p.apiVersion));
    vkGetPhysicalDeviceMemoryProperties(g.phys, &g.mem);
    VkQueueFamilyProperties qf[16]; n = 16; vkGetPhysicalDeviceQueueFamilyProperties(g.phys, &n, qf);
    while (g.fam < n && !(qf[g.fam].queueFlags & VK_QUEUE_COMPUTE_BIT)) g.fam++;
    VK(vkCreateDevice(g.phys, &(VkDeviceCreateInfo){ VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &(VkDeviceQueueCreateInfo){ VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = g.fam,
            .queueCount = 1, .pQueuePriorities = &(float){ 1 } } }, NULL, &g.dev));
    vkGetDeviceQueue(g.dev, g.fam, 0, &g.q);

    VkDescriptorSetLayoutBinding lb[5];
    for (int i = 0; i < 5; i++) lb[i] = (VkDescriptorSetLayoutBinding){ i, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT };
    VK(vkCreateDescriptorSetLayout(g.dev, &(VkDescriptorSetLayoutCreateInfo){ VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, .bindingCount = 5, .pBindings = lb }, NULL, &g.dsl));
    VK(vkCreatePipelineLayout(g.dev, &(VkPipelineLayoutCreateInfo){ VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO, .setLayoutCount = 1, .pSetLayouts = &g.dsl }, NULL, &g.pl));
    VK(vkCreateCommandPool(g.dev, &(VkCommandPoolCreateInfo){ VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, .queueFamilyIndex = g.fam }, NULL, &g.pool));
    VkDescriptorPool dp;
    VK(vkCreateDescriptorPool(g.dev, &(VkDescriptorPoolCreateInfo){ VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO, .maxSets = SLOTS, .poolSizeCount = 1,
        .pPoolSizes = &(VkDescriptorPoolSize){ VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 5 * SLOTS } }, NULL, &dp));

    const VkBufferUsageFlags ST = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, DST = VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    const VkMemoryPropertyFlags LOC = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, HOST = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    if (!buf(&g.lut, (94 + 19 + 256 + 2048) * 4, ST, LOC, HOST) ||
        !buf(&g.back, MAXBLK * 4096, DST, VK_MEMORY_PROPERTY_HOST_CACHED_BIT, HOST)) return 0;
    uint32_t *l = g.lut.p; MqcState m; ff_mqc_init_contexts(&m);
    for (int i = 0; i < 94; i++) *l++ = t1f_mq[i].qe | t1f_mq[i].nmps << 16 | (uint32_t)t1f_mq[i].nlps << 24;
    for (int i = 0; i < 19; i++) *l++ = m.cx_states[i];
    for (int i = 0; i < 256; i++) *l++ = t1f_sgn_lut[i];
    for (int i = 0; i < 2048; i++) *l++ = t1f_sig_lut[i >> 9][i & 511];
    for (int i = 0; i < SLOTS; i++) {
        if (!buf(&g.s[i].blocks, 8 + MAXBLK * sizeof(Block), ST, LOC, HOST) || !buf(&g.s[i].data, 4 << 20, ST, LOC, HOST) ||
            !buf(&g.s[i].px, MAXBLK * 4096, ST | DST | VK_BUFFER_USAGE_TRANSFER_SRC_BIT, 0, LOC) ||
            !buf(&g.s[i].flags, MAXBLK * 340 * 4, ST | DST, 0, LOC)) return 0;
        VK(vkAllocateDescriptorSets(g.dev, &(VkDescriptorSetAllocateInfo){ VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO, .descriptorPool = dp, .descriptorSetCount = 1, .pSetLayouts = &g.dsl }, &g.s[i].ds));
        Buf *b[5] = { &g.s[i].blocks, &g.s[i].data, &g.lut, &g.s[i].px, &g.s[i].flags };
        for (int j = 0; j < 5; j++)
            vkUpdateDescriptorSets(g.dev, 1, &(VkWriteDescriptorSet){ VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = g.s[i].ds, .dstBinding = j,
                .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .pBufferInfo = &(VkDescriptorBufferInfo){ b[j]->b, 0, VK_WHOLE_SIZE } }, 0, NULL);
        VK(vkAllocateCommandBuffers(g.dev, &(VkCommandBufferAllocateInfo){ VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = g.pool, .commandBufferCount = 1 }, &g.s[i].cb));
        VK(vkCreateFence(g.dev, &(VkFenceCreateInfo){ VK_STRUCTURE_TYPE_FENCE_CREATE_INFO }, NULL, &g.s[i].fence));
    }
    const struct { const uint32_t *c; size_t n; } sh[3] = { { t1_0, sizeof t1_0 }, { t1_1, sizeof t1_1 }, { t1_2, sizeof t1_2 } };
    for (int i = 0; i < 3; i++) {
        if (i == 1 && p.limits.maxComputeSharedMemorySize < 359 * 16 * 4) continue;
        VkShaderModule mod;
        VK(vkCreateShaderModule(g.dev, &(VkShaderModuleCreateInfo){ VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, .codeSize = sh[i].n, .pCode = sh[i].c }, NULL, &mod));
        VkResult r = vkCreateComputePipelines(g.dev, NULL, 1, &(VkComputePipelineCreateInfo){ VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO, .layout = g.pl,
            .stage = { VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage = VK_SHADER_STAGE_COMPUTE_BIT, .module = mod, .pName = "main" } }, NULL, &g.pipe[i]);
        if (r) { out("Shader %d refused (%d)", i, r); g.pipe[i] = 0; }
    }
    return 1;
}

/* Pictures at frames[first...], into slots slot...; the first slot's fence and command buffer stand for all. */
static int gpu_submit(int slot, int count, int first, int mode, int v, int readback) {
    VkCommandBuffer cb = g.s[slot].cb; uint32_t groups[BATCH], n = 0;
    VK(vkBeginCommandBuffer(cb, &(VkCommandBufferBeginInfo){ VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO }));
    for (int c = 0; c < count; c++) {
        const Frame *f = &frames[(first + c) % nframes];
        if (f->n > MAXBLK || f->size > 4 << 20) { out("Picture too big"); return 0; }
        uint32_t *h = g.s[slot + c].blocks.p; Block *b = (Block *)(h + 2);
        n = 0;
        // Longest first is how they come, so that neighbours take equally long; shortened ones go after the others.
        // A readback keeps the order and the empty ones, to stay in step with the CPU's list.
        for (int cut = 0; cut < (readback ? 1 : 2); cut++)
            for (uint32_t i = 0; i < f->n; i++) {
                uint32_t p = passes(&f->b[i], mode);
                if (readback || (p && cut == (p != (f->b[i].passes & 0xffff)))) { b[n] = f->b[i]; b[n++].passes = p; }
            }
        h[0] = n; memcpy(g.s[slot + c].data.p, f->data, f->size);
        groups[c] = v == 1 ? (n + 15) / 16 : (n + 63) / 64;
        vkCmdFillBuffer(cb, g.s[slot + c].px.b, 0, (VkDeviceSize)n * 4096, 0);
        if (v == 2) vkCmdFillBuffer(cb, g.s[slot + c].flags.b, 0, (VkDeviceSize)groups[c] * 64 * 340 * 4, 0);
    }
    VkMemoryBarrier mb = { VK_STRUCTURE_TYPE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT, .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT };
    vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 1, &mb, 0, NULL, 0, NULL);
    vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, g.pipe[v]);
    for (int c = 0; c < count; c++) {
        vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, g.pl, 0, 1, &g.s[slot + c].ds, 0, NULL);
        vkCmdDispatch(cb, groups[c], 1, 1);
    }
    if (readback) {
        mb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT; mb.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 1, &mb, 0, NULL, 0, NULL);
        vkCmdCopyBuffer(cb, g.s[slot].px.b, g.back.b, 1, &(VkBufferCopy){ 0, 0, (VkDeviceSize)n * 4096 });
        mb.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT; mb.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &mb, 0, NULL, 0, NULL);
    }
    VK(vkEndCommandBuffer(cb));
    VK(vkQueueSubmit(g.q, 1, &(VkSubmitInfo){ VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cb }, g.s[slot].fence));
    g.s[slot].busy = count;
    return 1;
}
static int gpu_wait(int slot) {
    if (!g.s[slot].busy) return 1;
    g.s[slot].busy = 0;
    VK(vkWaitForFences(g.dev, 1, &g.s[slot].fence, 1, 20000000000ull));
    VK(vkResetFences(g.dev, 1, &g.s[slot].fence));
    return 1;
}

static int gpu_run(int mode, int v, int batch, double secs, double *first, double *last) {
    double w = FFMIN(5, secs / 2), t0 = now(), t, tl = 0; int done = 0, at_last = 0, i = 0, ok = 1;
    *first = 0;
    while (ok && (t = now() - t0) < secs) {
        if (!*first && t >= w && done) *first = done / t;
        if (!tl && t >= secs - w) { tl = t; at_last = done; }
        int s = i / batch % 2 * batch; done += g.s[s].busy;
        ok = gpu_wait(s) && gpu_submit(s, batch, i, mode, v, 0);
        i += batch;
    }
    t = now() - t0;
    *last = (done - at_last) / FFMAX(t - tl, 1e-9); if (!*first) *first = done / t;
    for (int s = 0; s < SLOTS; s++) ok &= gpu_wait(s);
    return ok;
}

static int check(int v) { // every pixel, all three sharpnesses; all pictures on a PC, two on a phone
    Jpeg2000T1Context *t = malloc(sizeof(*t)); int bad = 0;
#ifdef __ANDROID__
    const int count = FFMIN(nframes, 2);
#else
    const int count = nframes;
#endif
    for (int i = 0; i < count * 3; i++) {
        const Frame *f = &frames[i / 3];
        if (!gpu_submit(0, 1, i / 3, i % 3, v, 1) || !gpu_wait(0)) { free(t); return -1; }
        for (uint32_t j = 0; j < f->n; j++) {
            const int32_t *p = (int32_t *)g.back.p + j * 1024; int d = 0;
            cpu_block(t, f, &f->b[j], i % 3);
            for (uint32_t y = 0; y < f->b[j].h; y++) d |= memcmp(p + y * 32, t->data + y * 34, f->b[j].w * 4);
            bad += d != 0;
        }
    }
    free(t); return bad;
}

void ff_jpeg2000_init_tier1_luts(void);
void run_all(const uint8_t *data, size_t size, double secs, void (*print)(const char *)) {
    static const char *names[3] = { "private", "shared", "buffer" }, *sharp[3] = { "2K", "1.5K", "1K" };
    double a, b, best = 0, r[2][2][2] = { 0 }; int pick = -1, batch = 1;
    say = print;
    ff_jpeg2000_init_tier1_luts(); t1f_init();
    if (!load(data, size)) { out("Bad test data"); return; }
    out("CPU: %ld cores", sysconf(_SC_NPROCESSORS_CONF));
    if (gpu_init())
        for (int v = 0; v < 3; v++) {
            if (!g.pipe[v]) continue;
            int bad = check(v);
            if (bad) { out("Shader %s: %s", names[v], bad < 0 ? "failed" : "WRONG RESULT, left out"); if (bad < 0) break; continue; }
            for (int n = 1; n <= BATCH; n *= 4) {
                if (!gpu_run(0, v, n, FFMIN(secs, 4), &a, &b)) break;
                out("Shader %s: correct, %d at once, %.1f pictures/s", names[v], n, b);
                if (b > best) { best = b; pick = v; batch = n; }
            }
        }
    for (int m = 0; m < 2; m++) {
        cpu_run(m, secs, &r[m][0][0], &r[m][0][1]);
        out("%s, CPU: %.1f/s at first, %.1f/s after %.0f s", sharp[m], r[m][0][0], r[m][0][1], secs);
        if (pick < 0 || !gpu_run(m, pick, batch, secs, &r[m][1][0], &r[m][1][1])) continue;
        out("%s, Vulkan: %.1f/s at first, %.1f/s after %.0f s", sharp[m], r[m][1][0], r[m][1][1], secs);
    }
    out("Films need 24/s. This is the main step only, so real playback is a little slower than either number.");
    out("DONE");
}

#ifdef __ANDROID__
#include <jni.h>
static JNIEnv *je; static jobject jo; static jmethodID jm;
static void jsay(const char *s) { jstring t = (*je)->NewStringUTF(je, s); (*je)->CallVoidMethod(je, jo, jm, t); (*je)->DeleteLocalRef(je, t); }
JNIEXPORT void JNICALL Java_app_boobplayer_speedtest_MainActivity_run(JNIEnv *e, jobject o, jobject buf, jdouble secs) {
    je = e; jo = o; jm = (*e)->GetMethodID(e, (*e)->GetObjectClass(e, o), "say", "(Ljava/lang/String;)V");
    run_all((*e)->GetDirectBufferAddress(e, buf), (*e)->GetDirectBufferCapacity(e, buf), secs, jsay);
}
#else
static void psay(const char *s) { puts(s); fflush(stdout); }
int main(int c, char **v) {
    FILE *f = fopen(v[1], "rb"); fseek(f, 0, SEEK_END); long n = ftell(f); rewind(f);
    uint8_t *p = malloc(n); if (fread(p, 1, n, f) != n) return 1;
    run_all(p, n, c > 2 ? atof(v[2]) : 10, psay);
}
#endif
