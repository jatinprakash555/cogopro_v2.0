#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#include <android/log.h>
#include <algorithm>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "CogoProNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef int (*token_callback_t)(const char * bytes, int len, void * user_data);

namespace {
    llama_model * g_model = nullptr;
    llama_context * g_ctx = nullptr;
    mtmd_context * g_mtmd = nullptr;
    int g_n_threads = 4;
    int g_n_ctx = 2048;
    std::string g_mmproj_path;
    std::string g_backend_info = "Not initialized";
    std::string g_last_stop_reason = "NONE";
}

extern "C" {

void cogopro_cpp_release() {
    if (g_mtmd) {
        mtmd_free(g_mtmd);
        g_mtmd = nullptr;
    }
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_mmproj_path.clear();
    g_backend_info = "Released";
}

int cogopro_cpp_init(
    const char * model_path,
    const char * mmproj_path,
    int n_threads,
    int n_ctx
) {
    cogopro_cpp_release();

    if (!model_path || std::strlen(model_path) == 0) {
        LOGE("Invalid model path");
        return -1;
    }

    llama_backend_init();

    g_n_threads = std::max(1, n_threads);
    g_n_ctx = std::max(512, n_ctx);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;

    LOGI("Loading Bonsai GGUF model: %s", model_path);
    g_model = llama_model_load_from_file(model_path, mparams);
    if (!g_model) {
        LOGE("Failed to load model: %s", model_path);
        return -2;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(g_n_ctx);
    cparams.n_batch = 512;
    cparams.n_ubatch = 512;
    cparams.n_threads = g_n_threads;
    cparams.n_threads_batch = std::max(g_n_threads, 6);
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama_context");
        cogopro_cpp_release();
        return -3;
    }

    bool has_vision = (mmproj_path && std::strlen(mmproj_path) > 0);
    g_mmproj_path = has_vision ? std::string(mmproj_path) : "";

    g_backend_info = std::string("Rust + C++ (PrismML llama.cpp | ") +
                     std::to_string(g_n_threads) + "T" +
                     (has_vision ? " | Vision Ready)" : " | Text)");
    LOGI("Initialized: %s", g_backend_info.c_str());
    return 0;
}

int cogopro_cpp_generate(
    const char * prompt,
    const char * image_path,
    token_callback_t on_token,
    void * user_data
) {
    if (!g_model || !g_ctx || !prompt) {
        return -1;
    }

    // Reset KV cache per turn for clean, deterministic multimodal & text state
    llama_memory_clear(llama_get_memory(g_ctx), true);

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    llama_pos n_past = 0;

    bool want_image = (image_path != nullptr && std::strlen(image_path) > 0);
    if (want_image && g_mtmd == nullptr && !g_mmproj_path.empty()) {
        mtmd_context_params vparams = mtmd_context_params_default();
        vparams.use_gpu = false;
        vparams.n_threads = std::max(g_n_threads, 6);
        vparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
        vparams.image_min_tokens = 64;
        vparams.image_max_tokens = 256;
        vparams.print_timings = false;
        vparams.warmup = false;

        g_mtmd = mtmd_init_from_file(g_mmproj_path.c_str(), g_model, vparams);
        if (g_mtmd) {
            LOGI("Lazy-loaded multimodal projector: %s", g_mmproj_path.c_str());
        } else {
            LOGE("Warning: failed to load mmproj: %s", g_mmproj_path.c_str());
        }
    }

    bool use_vision = (want_image && g_mtmd != nullptr);

    if (use_vision) {
        mtmd_helper_init_opt opt = mtmd_helper_init_opt_default();
        mtmd_helper_bitmap_wrapper bmp = mtmd_helper_bitmap_init_from_file(g_mtmd, image_path, false, opt);
        if (!bmp.bitmap) {
            LOGE("Failed to decode image: %s", image_path);
            return -4;
        }

        std::string full_prompt = std::string(mtmd_default_marker()) + "\n" + prompt;
        mtmd_input_text inp_text{
            full_prompt.c_str(),
            full_prompt.size(),
            true,
            true
        };

        mtmd_input_chunks * chunks = mtmd_input_chunks_init();
        const mtmd_bitmap * bitmaps[1] = { bmp.bitmap };
        int32_t tok_rc = mtmd_tokenize(g_mtmd, chunks, &inp_text, bitmaps, 1);
        mtmd_bitmap_free(bmp.bitmap);

        if (tok_rc != 0) {
            LOGE("mtmd_tokenize failed: %d", tok_rc);
            mtmd_input_chunks_free(chunks);
            return -5;
        }

        llama_pos new_n_past = 0;
        int32_t eval_rc = mtmd_helper_eval_chunks(
            g_mtmd,
            g_ctx,
            chunks,
            0,
            0,
            512,
            true,
            &new_n_past
        );
        mtmd_input_chunks_free(chunks);

        if (eval_rc != 0) {
            LOGE("mtmd_helper_eval_chunks failed: %d", eval_rc);
            return -6;
        }
        n_past = new_n_past;
    } else {
        int32_t prompt_len = static_cast<int32_t>(std::strlen(prompt));
        int32_t n_tokens = -llama_tokenize(vocab, prompt, prompt_len, nullptr, 0, true, true);
        if (n_tokens <= 0) {
            LOGE("Failed to tokenize prompt");
            return -7;
        }

        std::vector<llama_token> tokens(static_cast<size_t>(n_tokens));
        if (llama_tokenize(vocab, prompt, prompt_len, tokens.data(), n_tokens, true, true) < 0) {
            LOGE("Tokenization error");
            return -8;
        }

        const int32_t batch_size = 512;
        for (int32_t offset = 0; offset < n_tokens; offset += batch_size) {
            int32_t chunk = std::min(batch_size, n_tokens - offset);
            llama_batch batch = llama_batch_get_one(tokens.data() + offset, chunk);
            if (llama_decode(g_ctx, batch) != 0) {
                LOGE("llama_decode failed on prompt at offset %d", offset);
                return -9;
            }
        }
        n_past = n_tokens;
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.80f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.0f, 0.0f, 1.5f));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    const int max_new_tokens = 2048;
    char piece_buf[512];
    const char * stop_reason = "MAX_TOKENS";
    int generated = 0;

    for (; generated < max_new_tokens; ++generated) {
        if (n_past >= g_n_ctx - 4) {
            stop_reason = "CTX_FULL";
            break;
        }

        llama_token next_tok = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, next_tok)) {
            stop_reason = "EOG";
            break;
        }

        int32_t n = llama_token_to_piece(vocab, next_tok, piece_buf, sizeof(piece_buf), 0, false);
        if (n > 0 && on_token) {
            int abort_flag = on_token(piece_buf, n, user_data);
            if (abort_flag != 0) {
                stop_reason = "ABORTED";
                break;
            }
        }

        llama_batch next_batch = llama_batch_get_one(&next_tok, 1);
        if (llama_decode(g_ctx, next_batch) != 0) {
            LOGE("llama_decode failed at step %d (n_past=%d)", generated, n_past);
            stop_reason = "DECODE_ERR";
            break;
        }
        n_past += 1;
    }

    g_last_stop_reason = stop_reason;
    LOGI("Generation finished: tokens=%d, n_past=%d/%d, reason=%s", generated, n_past, g_n_ctx, stop_reason);
    llama_sampler_free(smpl);
    return 0;
}

const char * cogopro_cpp_backend_info() {
    return g_backend_info.c_str();
}

const char * cogopro_cpp_last_stop_reason() {
    return g_last_stop_reason.c_str();
}

} // extern "C"
