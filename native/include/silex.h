#ifndef SILEX_H
#define SILEX_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

/* ABI = major:minor. Append fields only. Strings are NUL-terminated UTF-8,
 * borrowed for the call (NULL optional fields mean empty). Never free across
 * the boundary. Each object has a single owner; only cancel/answer may race
 * resolve/execute. No concurrent free. Callbacks are synchronous on the caller
 * thread; no re-entry except cancel/answer. Do not unwind across the ABI. */
#define SX_ABI 0x00010001u
enum sx_status { SX_OK, SX_ERROR, SX_UNSUPPORTED, SX_INVALID, SX_CANCELLED, SX_STALE, SX_UNAVAILABLE, SX_BUSY };
enum sx_action { SX_INSTALL = 1, SX_REMOVE, SX_UPGRADE, SX_DOWNGRADE, SX_REINSTALL, SX_ROLLBACK, SX_MARK_USER };
#define SX_CAP(action) (UINT64_C(1) << (action))
#define SX_CAP_REPOS (UINT64_C(1) << 16)
#define SX_CAP_LOCAL (UINT64_C(1) << 17)
#define SX_CAP_URL (UINT64_C(1) << 18)
#define SX_CAP_DELTA (UINT64_C(1) << 19)
#define SX_CAP_UPDATES (UINT64_C(1) << 20)
#define SX_CAP_RELATIONS (UINT64_C(1) << 21)
/* RELATIONS accepts a JSON list of exact package specs. Each PACKAGE has
 * before=relation, message=capability, after=EVR.arch. PROVIDERS accepts
 * a capability; REQUIRED_BY accepts an installed package spec. */
enum sx_query_kind { SX_VERSIONS = 1, SX_INSTALLED, SX_UPDATES, SX_REPOS, SX_RELATIONS, SX_PROVIDERS, SX_REQUIRED_BY };
enum sx_reason { SX_USER, SX_DEPENDENCY, SX_REPLACEMENT, SX_INDIRECT, SX_WEAK_DEPENDENCY, SX_UNUSED };
enum sx_stage { SX_QUEUED, SX_RESOLVING, SX_PREPARED, SX_AUTHORIZING, SX_DOWNLOADING,
    SX_VERIFYING, SX_EXECUTING, SX_FINALIZING, SX_COMPLETED, SX_FAILED, SX_ABORTED, SX_WAITING_FOR_INPUT };
enum sx_kind { SX_STAGE, SX_CHANGE, SX_PACKAGE, SX_PROGRESS, SX_LOG, SX_PROBLEM, SX_QUESTION, SX_RESULT, SX_BACKEND };
#define SX_CANCELLABLE 1u
#define SX_IS_INSTALLED 2u
#define SX_IS_UPDATE 4u
#define SX_REBOOT 8u
#define SX_SIZE_UNKNOWN INT64_MIN

typedef struct sx_request {
    uint32_t size, action;
    const char *name, *version, *source, *options; /* exact ID, version, path/URL, backend JSON */
} sx_request;

typedef struct sx_event {
    uint32_t size, kind, stage, flags, action, reason;
    int32_t code; /* sx_status for RESULT; plugin-specific otherwise */
    const char *name, *before, *after, *source, *message;
    int64_t download, disk; /* bytes; disk signed delta; SX_SIZE_UNKNOWN if unavailable */
    uint64_t current, total; /* progress; total=0 for indeterminate; BACKEND total=capabilities */
} sx_event;
typedef void (*sx_sink)(void *ctx, const sx_event *event);

typedef struct sx_host {
    uint32_t size, abi;
    void *ctx;
    sx_sink emit; /* CHANGE only during prepare; PACKAGE only during query */
    int32_t (*cancelled)(void *ctx);
    int32_t (*ask)(void *ctx, const sx_event *question); /* 1 yes, 0 no, -1 cancelled */
} sx_host;

/* Descriptor and id remain static until dlclose. open may only keep its own
 * allocations. Host is borrowed per operation. prepare must not mutate the
 * system: return all changes and an owned opaque plan on success. Copy any
 * inputs needed later. destroy_plan is called once per non-NULL output, even
 * on failure. execute only this plan; return SX_STALE before any mutation if
 * its inputs changed. Exact version means backend-specific installable ID. */
typedef struct sx_backend {
    uint32_t size, abi;
    const char *id;
    uint64_t capabilities;
    int32_t (*open)(void **instance, const char *config, const sx_host *host);
    void (*close)(void *instance);
    int32_t (*query)(void *instance, uint32_t kind, const char *name, const sx_host *host);
    int32_t (*prepare)(void *instance, const sx_request *requests, size_t count, const sx_host *host, void **plan);
    int32_t (*execute)(void *instance, void *plan, const sx_host *host);
    void (*destroy_plan)(void *instance, void *plan);
    const void *(*extension)(void *instance, const char *name, uint32_t abi, uint32_t min_size);
} sx_backend;
/* Sole required plugin export. Return NULL on incompatible ABI or host size. */
const sx_backend *silex_backend(uint32_t abi, uint32_t host_size);

/* Public core API. Load trusted absolute plugin paths only. Discovery reports
 * BACKEND(name=id,source=path,total=capabilities) without opening sessions.
 * Destroy all transactions before their plugin. All calls except answer and
 * cancel are serialized per plugin by its owner. */
typedef struct sx_plugin sx_plugin;
typedef struct sx_tx sx_tx;
uint32_t sx_version(void);
int32_t sx_discover(const char *directory, sx_sink sink, void *ctx);
int32_t sx_open(const char *path, const char *config, sx_sink sink, void *ctx, sx_plugin **out);
void sx_close(sx_plugin *plugin);
const void *sx_extension(sx_plugin *plugin, const char *name, uint32_t abi, uint32_t min_size);
int32_t sx_query(sx_plugin *plugin, uint32_t kind, const char *name, sx_sink sink, void *ctx);
sx_tx *sx_create(sx_plugin *plugin, sx_sink sink, void *ctx);
/* put copies the request and replaces any request for the same name. */
int32_t sx_put(sx_tx *tx, const sx_request *request);
int32_t sx_remove(sx_tx *tx, const char *name);
int32_t sx_resolve(sx_tx *tx);
uint64_t sx_revision(const sx_tx *tx);
/* Confirm the last prepared revision. Rechecks the plan before committing. */
int32_t sx_execute(sx_tx *tx, uint64_t revision);
int32_t sx_cancel(sx_tx *tx);
int32_t sx_answer(sx_tx *tx, int32_t yes);
void sx_destroy(sx_tx *tx);
#ifdef __cplusplus
}
#endif
#endif
