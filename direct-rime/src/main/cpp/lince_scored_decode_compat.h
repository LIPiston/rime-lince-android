/*
 * lince_scored_decode.h — private single-consumer C ABI for lince scored decode.
 * Not part of the public RimeApi table. ABI version 1.
 *
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
#ifndef LINCE_SCORED_DECODE_H_
#define LINCE_SCORED_DECODE_H_

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The header macro is intentionally overridable: direct-rime includes it with
 * LINCE_SCORED_DECODE_EXPORT defined as __attribute__((weak)) to bind the builtin
 * static archive directly without exporting dynamic symbols. */
#ifndef LINCE_SCORED_DECODE_EXPORT
#if defined(_WIN32)
#define LINCE_SCORED_DECODE_EXPORT
#elif defined(__GNUC__) || defined(__clang__)
#define LINCE_SCORED_DECODE_EXPORT __attribute__((visibility("default")))
#else
#define LINCE_SCORED_DECODE_EXPORT
#endif
#endif

#define LINCE_SCORED_DECODE_ABI_VERSION 1u

/* ---- result/status codes (returned by query and stored in result->status) ---- */
#define LINCE_SCORED_STATUS_OK               0
#define LINCE_SCORED_STATUS_UNSUPPORTED      1  /* schema/raw/mode not supported by decoder */
#define LINCE_SCORED_STATUS_INVALID_ARGUMENT 2  /* null pointer, size, bound, encoding, flag */
#define LINCE_SCORED_STATUS_PRIVACY_REQUIRED 3  /* session missing or private_mode/_no_learning not set */
#define LINCE_SCORED_STATUS_BUDGET_EXHAUSTED 4  /* budget_ms expired; no candidates returned */
#define LINCE_SCORED_STATUS_INTERNAL         5  /* allocation/internal failure; no candidates returned */

/* ---- query flags ---- */
#define LINCE_SCORED_QUERY_MODEL_ACTIVE    (1u << 0) /* caller's contextualModelActive value; must be confirmed by result->grammar_active */
#define LINCE_SCORED_QUERY_SUPPRESS_GRAMMAR (1u << 1) /* reserved for Causal LM fusion; v1 callers set 0 */
#define LINCE_SCORED_QUERY_KNOWN_FLAGS     (LINCE_SCORED_QUERY_MODEL_ACTIVE | LINCE_SCORED_QUERY_SUPPRESS_GRAMMAR)

/* ---- key candidate flags (may combine) ---- */
#define LINCE_KEY_FLAG_ACTUAL    (1u << 0) /* literal key at this position; cost == 0 */
#define LINCE_KEY_FLAG_ADJACENT  (1u << 1) /* layout-neighbour substitution candidate */
#define LINCE_KEY_FLAG_EXPLICIT  (1u << 2) /* fixed non-adjacent confusion (h->f, l->n, n->l) */
#define LINCE_KEY_FLAG_RESIDUAL  (1u << 3) /* residual projection applied to this candidate */
#define LINCE_KEY_FLAG_KNOWN_MASK 0x0Fu

/* ---- candidate flags ---- */
#define LINCE_SCORED_CAND_SECONDARY (1u << 0) /* rank >= 2 of its spelling; shares legacy secondary rules */
#define LINCE_SCORED_CAND_KNOWN_MASK 0x01u

/* ---- v1 limits (hard caps; query values must be within these ranges) ---- */
#define LINCE_SCORED_MAX_GRAMMAR_BONUS        100.0
#define LINCE_SCORED_MAX_RAW_LEN              64u
#define LINCE_SCORED_MAX_KEYS                 64u
#define LINCE_SCORED_MAX_KEY_CANDIDATES       512u /* 64 keys * 8 per key */
#define LINCE_SCORED_MAX_KEY_CANDIDATES_PER_KEY 8u /* actual key + up to 7 geometry/explicit substitutions */
#define LINCE_SCORED_MAX_MAX_SPELLINGS        96u
#define LINCE_SCORED_MAX_MAX_SENTENCES        32u
#define LINCE_SCORED_MAX_BEAM_WIDTH           64u
#define LINCE_SCORED_MAX_BUDGET_MS            24u
#define LINCE_SCORED_MAX_SPELLING_BYTES       25u
#define LINCE_SCORED_MAX_TEXT_BYTES           512u
#define LINCE_SCORED_MAX_STRINGS_BYTES        32768u
#define LINCE_SCORED_MAX_COST                 100.0
#define LINCE_SCORED_WEIGHT_FLOOR             (-10000.0) /* strictly greater than this */

/* Slots are caller-owned and fully initialized; callee never writes beyond data_size. */
typedef struct lince_scored_query_v1 {
    int32_t   data_size;          /* sizeof(lince_scored_query_v1) - sizeof(data_size) */
    uint32_t  abi_version;        /* LINCE_SCORED_DECODE_ABI_VERSION */
    uint32_t  flags;              /* LINCE_SCORED_QUERY_*; unknown bits rejected */
    uint32_t  raw_len;            /* 1..LINCE_SCORED_MAX_RAW_LEN; ASCII 'a'..'z' in v1 */
    uint32_t  key_count;          /* == raw_len; 1..LINCE_SCORED_MAX_KEYS */
    uint32_t  key_candidate_count;/* total entries in key_* flat arrays; <= MAX_KEY_CANDIDATES */
    uint32_t  max_spellings;      /* 1..MAX_MAX_SPELLINGS; distinct spellings decoded */
    uint32_t  max_sentences;      /* 1..MAX_MAX_SENTENCES; total candidate records returned */
    uint32_t  beam_width;         /* 1..MAX_BEAM_WIDTH */
    uint32_t  budget_ms;          /* 1..MAX_BUDGET_MS; soft deadline for the whole query */
    uintptr_t session;            /* private probe RimeSessionId; must be private_mode && _no_learning */
    const char*     raw;          /* raw_len bytes, not NUL-terminated required */
    const uint32_t* key_offsets;  /* key_count + 1 entries: offsets into key_* arrays */
    const uint8_t*  key_chars;    /* 'a'..'z' */
    const double*   key_costs;    /* finite, [0, MAX_COST] */
    const uint32_t* key_flags;    /* LINCE_KEY_FLAG_* subset; exactly one ACTUAL per key */
    double edit_cost_duplicate;          /* finite, [0, 100]; same values as PinyinCorrection.fullPinyinCosts */
    double edit_cost_deletion;           /* finite, [0, 100] */
    double edit_cost_insertion;          /* finite, [0, 100] */
    double edit_cost_nearby_deletion;    /* finite, [0, 100] */
    double edit_cost_transposition;      /* finite, [0, 100] */
} lince_scored_query_v1;

typedef struct lince_scored_candidate_v1 {
    uint32_t spelling_off; /* byte offset into result->strings; spelling_len bytes */
    uint32_t spelling_len; /* 2..LINCE_SCORED_MAX_SPELLING_BYTES; [a-z';] */
    uint32_t text_off;     /* byte offset into result->strings; text_len bytes */
    uint32_t text_len;     /* 1..LINCE_SCORED_MAX_TEXT_BYTES; strict UTF-8 */
    uint32_t covered_len;  /* == query.raw_len for v1 (whole-input coverage) */
    uint32_t flags;        /* LINCE_SCORED_CAND_*; unknown bits rejected */
    double   total_weight;      /* finite, (WEIGHT_FLOOR, 0]; log weight, LC2 scale */
    double   dictionary_weight; /* finite, (WEIGHT_FLOOR, 0]; dictionary/entry contribution */
    double   grammar_weight;    /* finite, (WEIGHT_FLOOR, +100]; 0.0 exactly when grammar inactive */
    double   spelling_cost;     /* finite, [0, MAX_COST]; >= 0; 0 for actual spelling */
} lince_scored_candidate_v1;

typedef struct lince_scored_result_v1 {
    int32_t   data_size;          /* sizeof(lince_scored_result_v1) - sizeof(data_size) */
    uint32_t  abi_version;        /* LINCE_SCORED_DECODE_ABI_VERSION */
    int32_t   status;             /* LINCE_SCORED_STATUS_*; equals query() return value */
    uint32_t  flags;              /* v1: must be 0; reserved */
    uint32_t  candidate_count;    /* 0 when status != OK; <= query.max_sentences */
    uint32_t  candidate_stride;   /* sizeof(lince_scored_candidate_v1) */
    uint32_t  strings_bytes;      /* total UTF-8 blob bytes; <= MAX_STRINGS_BYTES */
    uint32_t  expansions;         /* numeric: key/spelling expansions attempted */
    uint32_t  budget_exhausted;   /* 0 or 1 */
    uint32_t  grammar_active;     /* 0 or 1; 1 only if grammar weight actually applied */
    uint64_t  elapsed_us;         /* numeric: monotonic microseconds inside query */
    const lince_scored_candidate_v1* candidates; /* NULL when candidate_count == 0 */
    const char* strings;          /* NULL when strings_bytes == 0; not NUL-terminated required */
} lince_scored_result_v1;

#define LINCE_SCORED_RESULT_V1_INIT \
    { (int32_t)(sizeof(lince_scored_result_v1) - sizeof(int32_t)), \
      LINCE_SCORED_DECODE_ABI_VERSION, 0, 0, 0, 0, 0, 0, 0, 0, 0, NULL, NULL }

/* Returns LINCE_SCORED_DECODE_ABI_VERSION. Pure, no allocation, no session access. */
LINCE_SCORED_DECODE_EXPORT uint32_t lince_scored_decode_abi_version(void);

/*
 * Synchronous, side-effect-free decode on the calling thread.
 * Returns LINCE_SCORED_STATUS_*; if result != NULL and its header is writable, result->status
 * matches the return value. On any non-OK status, result has no candidates/strings.
 * Caller must initialize result with LINCE_SCORED_RESULT_V1_INIT before calling.
 * query and result must not alias. Never retains pointers after return.
 */
LINCE_SCORED_DECODE_EXPORT int32_t lince_scored_decode_query(
    const lince_scored_query_v1* query, lince_scored_result_v1* result);

/*
 * Releases buffers owned by result and zeroes its pointer/count fields.
 * Safe on NULL and on an already-freed/zeroed result. Must be the free function
 * from the same engine binding that produced result (allocator pairing).
 */
LINCE_SCORED_DECODE_EXPORT void lince_scored_decode_free(lince_scored_result_v1* result);

#ifdef __cplusplus
} /* extern "C" */
#endif

#endif /* LINCE_SCORED_DECODE_H_ */
