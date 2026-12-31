#include "silex.h"
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

/* Test-only deterministic backend, never installed by the default target. */
typedef struct {
    int active, executions, stale;
} counters;
typedef struct {
    int ask, fail, slow, reboot, spam;
} plan;
static int start(void **out, const char *config, const sx_host *h) {
    (void)config;
    (void)h;
    *out = calloc(1, sizeof(counters));
    return *out ? SX_OK : SX_ERROR;
}
static void stop(void *p) { free(p); }
static void send(const sx_host *h, sx_event e) {
    e.size = sizeof(e);
    h->emit(h->ctx, &e);
}
static int query(void *p, uint32_t kind, const char *name, const sx_host *h) {
    (void)p;
    if (kind == SX_REPOS)
        return SX_UNSUPPORTED;
    if (*name && strcmp(name, "demo"))
        return SX_OK;
    sx_event e = {.kind = SX_PACKAGE,
                  .flags = SX_IS_INSTALLED,
                  .name = "demo",
                  .after = "1",
                  .source = "local"};
    if (kind != SX_UPDATES)
        send(h, e);
    e.after = "2";
    e.flags = SX_IS_UPDATE;
    e.source = "repo";
    if (kind != SX_INSTALLED)
        send(h, e);
    return SX_OK;
}
static int prepare(void *p, const sx_request *items, size_t n, const sx_host *h, void **out) {
    counters *stats = p;
    plan *job = calloc(1, sizeof(*job));
    if (!job)
        return SX_ERROR;
    *out = job;
    ++stats->active;
    for (size_t i = 0; i < n; ++i) {
        const sx_request *r = &items[i];
        if (h->cancelled(h->ctx))
            return SX_CANCELLED;
        if (!strcmp(r->name, "broken")) {
            send(h, (sx_event){.kind = SX_PROBLEM, .message = "missing dependency", .code = 42});
            return SX_ERROR;
        }
        job->ask |= !strcmp(r->name, "ask");
        job->fail |= !strcmp(r->name, "fail");
        job->slow |= !strcmp(r->name, "slow");
        job->reboot |= !strcmp(r->name, "reboot");
        job->spam |= !strcmp(r->name, "spam");
        sx_event e = {.kind = SX_CHANGE,
                      .action = r->action,
                      .name = r->name,
                      .source = r->source,
                      .before = r->action == SX_INSTALL ? "" : "1",
                      .after = *r->version ? r->version : "2",
                      .download = 512,
                      .disk = 1024};
        if (r->action == SX_REMOVE) {
            e.after = "";
            e.disk = -512;
            e.download = 0;
        }
        if (!strcmp(r->name, "stale") && stats->stale++)
            e.after = "3";
        send(h, e);
        if (!strcmp(r->name, "demo"))
            send(h, (sx_event){.kind = SX_CHANGE,
                               .action = SX_INSTALL,
                               .name = "libdemo",
                               .reason = SX_DEPENDENCY,
                               .after = "1",
                               .download = 256,
                               .disk = 512});
    }
    return SX_OK;
}
static int execute(void *p, void *handle, const sx_host *h) {
    plan *job = handle;
    ((counters *)p)->executions++;
    if (job->ask) {
        sx_event question = {.size = sizeof(question), .message = "Trust this key?"};
        int answer = h->ask(h->ctx, &question);
        if (answer <= 0)
            return answer < 0 ? SX_CANCELLED : SX_ERROR;
    }
    send(h, (sx_event){.kind = SX_STAGE, .stage = SX_DOWNLOADING, .flags = SX_CANCELLABLE});
    for (int i = 0; i < (job->slow ? 150 : 2); ++i) {
        if (h->cancelled(h->ctx))
            return SX_CANCELLED;
        send(h, (sx_event){.kind = SX_PROGRESS,
                           .stage = SX_DOWNLOADING,
                           .name = i % 2 ? "demo" : "libdemo",
                           .current = i + 1,
                           .total = job->slow ? 150 : 2});
        if (job->slow)
            usleep(20000);
    }
    send(h, (sx_event){.kind = SX_STAGE, .stage = SX_VERIFYING});
    if (h->cancelled(h->ctx))
        return SX_CANCELLED;
    send(h, (sx_event){.kind = SX_STAGE, .stage = SX_EXECUTING});
    for (int i = 0; i < (job->spam ? 2000 : 1); ++i)
        send(h, (sx_event){.kind = SX_LOG,
                           .stage = SX_EXECUTING,
                           .message = "applying transaction · 执行中"});
    if (job->fail) {
        send(h, (sx_event){.kind = SX_PROBLEM, .message = "execution failed"});
        return SX_ERROR;
    }
    send(h, (sx_event){
                .kind = SX_STAGE, .stage = SX_FINALIZING, .flags = job->reboot ? SX_REBOOT : 0});
    return SX_OK;
}
static void destroy(void *p, void *job) {
    ((counters *)p)->active--;
    free(job);
}
static const void *extension(void *p, const char *name, uint32_t abi, uint32_t size) {
    return !strcmp(name, "test.counters") && abi == 1 && size <= sizeof(counters) ? p : NULL;
}
const sx_backend *silex_backend(uint32_t abi, uint32_t size) {
#ifndef MOCK_ID
#define MOCK_ID "mock"
#endif
    static const sx_backend b = {sizeof(b), SX_ABI,  MOCK_ID,   0x7e | SX_CAP_UPDATES,
                                 start,     stop,    query,    prepare,
                                 execute,   destroy, extension};
    return abi == SX_ABI && size >= sizeof(sx_host) ? &b : NULL;
}
