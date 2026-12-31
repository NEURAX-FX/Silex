#include "silex.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define REQUIRE(expr)                                                                                        \
    do {                                                                                                     \
        if (!(expr)) {                                                                                       \
            fprintf(stderr, "FAILED %s:%d %s\n", __FILE__, __LINE__, #expr);                                 \
            exit(1);                                                                                         \
        }                                                                                                    \
    } while (0)

typedef struct {
    sx_tx *tx;
    int installed, available, repos, primary, dependency, complete, questions, reject;
    unsigned actions;
} observed;

static const char *str(const char *s) { return s ? s : ""; }
static void receive(void *ctx, const sx_event *e) {
    observed *o = ctx;
    switch (e->kind) {
    case SX_PACKAGE:
        printf("package %s %s %s flags=%u\n", str(e->name), str(e->after), str(e->source), e->flags);
        if (!strcmp(str(e->name), "silex-fixture")) {
            if (e->flags & SX_IS_INSTALLED)
                o->installed++;
            else
                o->available++;
        }
        o->repos++;
        break;
    case SX_CHANGE:
        printf("change %s action=%u reason=%u %s -> %s download=%lld disk=%lld\n", str(e->name), e->action,
               e->reason, str(e->before), str(e->after), (long long)e->download, (long long)e->disk);
        if (!strcmp(str(e->name), "silex-fixture"))
            o->primary++;
        if (e->reason == SX_USER)
            o->actions |= SX_CAP(e->action);
        if (!strcmp(str(e->name), "silex-fixture-lib") && e->reason == SX_DEPENDENCY)
            o->dependency++;
        break;
    case SX_QUESTION:
        REQUIRE(e->stage == SX_WAITING_FOR_INPUT && o->tx);
        REQUIRE(strstr(str(e->message), "file:///tmp/repo/key.asc"));
        REQUIRE(strstr(str(e->message), getenv("SILEX_FIXTURE_FINGERPRINT")));
        ++o->questions;
        if (!o->reject && o->questions == 1) {
            /* Without an agent, DNF5 requests explicit key confirmation. Only
             * now start the test's Polkit agent for authorization. */
            char ready;
            REQUIRE(write(1, "reviewed\n", 9) == 9);
            REQUIRE(read(0, &ready, 1) == 1 && ready == '1');
        }
        REQUIRE(!sx_answer(o->tx, !o->reject));
        break;
    case SX_RESULT:
        o->complete = e->stage == SX_COMPLETED;
        break;
    case SX_STAGE:
        printf("stage %u\n", e->stage);
        break;
    case SX_PROGRESS:
        printf("progress %s %llu/%llu\n", str(e->name), (unsigned long long)e->current,
               (unsigned long long)e->total);
        break;
    default:
        fprintf(stderr, "event %d: %s\n", e->code, str(e->message));
        break;
    }
}
static unsigned request(sx_tx *tx, unsigned action, const char *name, const char *version) {
    sx_request r = {.size = sizeof(r), .action = action, .name = name, .version = version};
    REQUIRE(!sx_put(tx, &r));
    return SX_CAP(action);
}

int main(int argc, char **argv) {
    REQUIRE(argc == 3);
    int reject = !strcmp(argv[2], "reject-key");
    int install = reject || !strcmp(argv[2], "rpm-install");
    int remove = !strcmp(argv[2], "rpm-remove");
    int mixed = !strcmp(argv[2], "mixed");
    REQUIRE(install || remove || mixed || !strcmp(argv[2], "downgrade"));
    /* Refuse any host invocation even if the user has a similarly named package. */
    REQUIRE(getenv("SILEX_ISOLATED_FIXTURE") && !strcmp(argv[1], "/silex/lib/libsx-dnf5.so"));
    sx_plugin *plugin = NULL;
    observed state = {.reject = reject};
    REQUIRE(!sx_open(argv[1], "", receive, &state, &plugin));
    if (!install) {
        REQUIRE(!sx_query(plugin, SX_REPOS, "", receive, &state) && state.repos > 0);
        state.available = state.installed = 0;
        REQUIRE(!sx_query(plugin, SX_VERSIONS, "silex-fixture", receive, &state));
        REQUIRE(state.available && state.installed);
    }
    state.tx = sx_create(plugin, receive, &state);
    REQUIRE(state.tx);
    unsigned expected;
    if (install) {
        expected = request(state.tx, SX_INSTALL, "silex-fixture", "1.0-1.noarch");
        expected |= request(state.tx, SX_INSTALL, "silex-fixture-old", "");
    } else if (mixed) {
        expected = request(state.tx, SX_UPGRADE, "silex-fixture", "");
        expected |= request(state.tx, SX_REINSTALL, "silex-fixture-lib", "");
        expected |= request(state.tx, SX_REMOVE, "silex-fixture-old", "");
        expected |= request(state.tx, SX_INSTALL, "silex-fixture-extra", "");
    } else if (remove) {
        expected = request(state.tx, SX_REMOVE, "silex-fixture", "");
        expected |= request(state.tx, SX_REMOVE, "silex-fixture-extra", "");
    } else {
        expected = request(state.tx, SX_DOWNGRADE, "silex-fixture", "1.0-1.noarch");
    }
    int rc = sx_resolve(state.tx);
    if (!rc) {
        REQUIRE(state.primary && (!install || state.dependency) && state.actions == expected);
        rc = sx_execute(state.tx, sx_revision(state.tx));
    }
    REQUIRE(reject ? (rc && !state.complete) : (!rc && state.complete));
    REQUIRE(!install || state.questions > 0);
    sx_destroy(state.tx);
    state.installed = 0;
    REQUIRE(!sx_query(plugin, SX_INSTALLED, "silex-fixture", receive, &state));
    REQUIRE(!!state.installed == (!reject && !remove));
    sx_close(plugin);
}
