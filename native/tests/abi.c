#include "silex.h"
#include <dlfcn.h>
#include <libgen.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CHECK(x)                                                                                   \
    do {                                                                                           \
        if (!(x)) {                                                                                \
            fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #x);                                \
            abort();                                                                               \
        }                                                                                          \
    } while (0)

typedef struct {
    sx_tx *tx;
    unsigned stages, changes, deps, packages, found, questions, result, cancel;
} record;

static void receive(void *ctx, const sx_event *event) {
    record *r = ctx;
    CHECK(event->size >= sizeof(*event));
    switch (event->kind) {
    case SX_BACKEND:
        CHECK(!strcmp(event->name, "mock") && event->total & SX_CAP(SX_UPGRADE));
        r->found++;
        break;
    case SX_PACKAGE:
        CHECK(!strcmp(event->name, "demo"));
        r->packages |= event->flags;
        break;
    case SX_CHANGE:
        r->changes++;
        r->deps += event->reason == SX_DEPENDENCY;
        if (!strcmp(event->name, "old"))
            CHECK(event->action == SX_REMOVE && event->disk < 0);
        break;
    case SX_QUESTION:
        r->questions++;
        CHECK(sx_answer(r->tx, 1) == SX_OK && sx_answer(r->tx, 1) == SX_INVALID);
        break;
    case SX_STAGE:
        r->stages |= 1u << event->stage;
        if (r->cancel && event->stage == SX_DOWNLOADING)
            CHECK(sx_cancel(r->tx) == SX_OK);
        if (event->stage == SX_EXECUTING)
            CHECK(sx_cancel(r->tx) == SX_BUSY);
        break;
    case SX_RESULT:
        r->result = event->stage;
        break;
    }
}

static void put(sx_tx *tx, unsigned action, const char *name) {
    sx_request req = {.size = sizeof(req), .name = name, .action = action};
    CHECK(sx_put(tx, &req) == SX_OK);
}

int main(int argc, char **argv) {
    CHECK(argc == 3 && sx_version() == SX_ABI);
    argv[1] = realpath(argv[1], NULL);
    argv[2] = realpath(argv[2], NULL);
    CHECK(argv[1] && argv[2]);
    void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    CHECK(lib);
    const sx_backend *(*entry)(uint32_t, uint32_t) = dlsym(lib, "silex_backend");
    CHECK(entry && !entry(2u << 16, sizeof(sx_host)) && !entry(SX_ABI, 1));
    dlclose(lib);
    record r = {0};
    sx_plugin *p = NULL;
    CHECK(sx_open(argv[2], NULL, receive, &r, &p) == SX_UNSUPPORTED && !p);
    char *dir = strdup(argv[1]);
    CHECK(sx_discover(dirname(dir), receive, &r) == SX_OK && r.found == 1);
    free(dir);
    CHECK(sx_open(argv[1], NULL, receive, &r, &p) == SX_OK);
    free(argv[1]);
    free(argv[2]);
    CHECK(sx_query(p, SX_VERSIONS, "demo", receive, &r) == SX_OK);
    CHECK(r.packages == (SX_IS_INSTALLED | SX_IS_UPDATE));
    CHECK(sx_query(p, SX_REPOS, "", receive, &r) == SX_UNSUPPORTED);
    typedef struct {
        int active, executions, stale;
    } counters;
    const counters *stats = sx_extension(p, "test.counters", 1, sizeof(*stats));
    CHECK(stats && !sx_extension(p, "test.counters", 2, sizeof(*stats)));
    r.tx = sx_create(p, receive, &r);
    CHECK(r.tx && sx_resolve(r.tx) == SX_INVALID);
    sx_request short_req = {.size = 4, .name = "x", .action = SX_INSTALL};
    CHECK(sx_put(r.tx, &short_req) == SX_INVALID);
    char name[] = "demo";
    put(r.tx, SX_UPGRADE, name);
    name[0] = 'X';
    put(r.tx, SX_INSTALL, "old");
    put(r.tx, SX_REMOVE, "old");
    CHECK(sx_resolve(r.tx) == SX_OK && r.changes == 3 && r.deps == 1 && !stats->active);
    uint64_t old = sx_revision(r.tx);
    CHECK(old && sx_remove(r.tx, "old") == SX_OK && !sx_revision(r.tx));
    CHECK(sx_execute(r.tx, old) == SX_STALE && !stats->executions);
    put(r.tx, SX_INSTALL, "ask");
    CHECK(sx_resolve(r.tx) == SX_OK);
    uint64_t current = sx_revision(r.tx);
    CHECK(current && current != old && sx_execute(r.tx, old) == SX_STALE);
    CHECK(sx_execute(r.tx, current) == SX_OK && r.questions == 1 && r.changes == 6);
    CHECK(r.result == SX_COMPLETED && r.stages == (1u << SX_COMPLETED) - 1);
    CHECK(sx_execute(r.tx, current) == SX_STALE && stats->executions == 1 && !stats->active);
    sx_destroy(r.tx);
    const char *cases[] = {"stale", "slow", "fail", "broken"};
    const int expected[] = {SX_STALE, SX_CANCELLED, SX_ERROR, SX_ERROR};
    for (int i = 0; i < 4; ++i) {
        r.tx = sx_create(p, receive, &r);
        r.cancel = i == 1;
        put(r.tx, SX_INSTALL, cases[i]);
        int rc = sx_resolve(r.tx);
        if (rc == SX_OK)
            rc = sx_execute(r.tx, sx_revision(r.tx));
        CHECK(rc == expected[i] && r.result == (i == 1 ? SX_ABORTED : SX_FAILED));
        CHECK(!stats->active && !sx_revision(r.tx));
        sx_destroy(r.tx);
    }
    CHECK(stats->executions == 3);
    sx_close(p);
    puts("ABI, grouped preview, stale confirmation, interaction, cancel, failure and teardown "
         "passed");
}
