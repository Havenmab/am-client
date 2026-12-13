#include "mask_dsp.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace sing {

namespace {
constexpr int kOlaFrames = MaskDsp::FRAMES + 3;  // 11
}  // namespace

MaskDsp::MaskDsp(int channels) : channels_(channels > 0 ? channels : 1) {
    fwd_ = kiss_fftr_alloc(N_FFT, 0, nullptr, nullptr);
    inv_ = kiss_fftr_alloc(N_FFT, 1, nullptr, nullptr);

    window_.resize(N_FFT);
    for (int n = 0; n < N_FFT; ++n) {
        // Same symmetric Hamming the model front end uses; the mask only makes
        // sense on the identical analysis grid.
        const double w = 0.54 - 0.46 * std::cos(2.0 * M_PI * n / (N_FFT - 1));
        window_[n] = static_cast<float>(w);
    }

    denom_.assign(OLA_LEN, 0.0f);
    for (int j = 0; j < kOlaFrames; ++j) {
        const int start = j * HOP;
        for (int i = 0; i < N_FFT; ++i) {
            const double w = static_cast<double>(window_[i]);
            denom_[start + i] = static_cast<float>(static_cast<double>(denom_[start + i]) + w * w);
        }
    }

    history_.assign(static_cast<size_t>(HISTORY) * channels_, 0.0f);
    prev_frames_.assign(static_cast<size_t>(3) * channels_ * N_FFT, 0.0f);
    ola_.assign(static_cast<size_t>(OLA_LEN) * channels_, 0.0);
    scratch_.assign(static_cast<size_t>(HISTORY + BLOCK) * channels_, 0.0f);
    fft_in_.assign(N_FFT, 0.0f);
    fft_cpx_.assign(N_FFT / 2 + 1, kiss_fft_cpx{0.0f, 0.0f});
}

MaskDsp::~MaskDsp() {
    if (fwd_) kiss_fftr_free(fwd_);
    if (inv_) kiss_fftr_free(inv_);
}

void MaskDsp::reset() {
    std::memset(history_.data(), 0, history_.size() * sizeof(float));
    std::memset(prev_frames_.data(), 0, prev_frames_.size() * sizeof(float));
}

void MaskDsp::apply(const float* pcm, const float* mask, float* out) {
    const int ch_count = channels_;
    constexpr double kInvN = 1.0 / static_cast<double>(N_FFT);
    std::fill(ola_.begin(), ola_.end(), 0.0);

    // 1. Analysis window of this block: history + new samples, interleaved.
    std::memcpy(scratch_.data(), history_.data(), history_.size() * sizeof(float));
    std::memcpy(scratch_.data() + static_cast<size_t>(HISTORY) * ch_count, pcm,
                static_cast<size_t>(BLOCK) * ch_count * sizeof(float));

    // 2. Cached last three frames of the previous block at hops 0, 512, 1024.
    for (int ch = 0; ch < ch_count; ++ch) {
        for (int j = 0; j < 3; ++j) {
            const float* src = prev_frames_.data() + (static_cast<size_t>(j) * ch_count + ch) * N_FFT;
            double* dst = ola_.data() + static_cast<size_t>(j * HOP) * ch_count + ch;
            for (int i = 0; i < N_FFT; ++i) {
                dst[static_cast<size_t>(i) * ch_count] += src[i];
            }
        }
    }

    // 3. Each of the 8 frames: window, FFT, multiply by the model's vocal ratio,
    //    inverse FFT, window again and overlap-add at hop (t + 3) * 512.
    for (int t = 0; t < FRAMES; ++t) {
        const int offset = t * HOP;
        for (int ch = 0; ch < ch_count; ++ch) {
            for (int i = 0; i < N_FFT; ++i) {
                fft_in_[i] = scratch_[static_cast<size_t>(offset + i) * ch_count + ch] * window_[i];
            }
            kiss_fftr(fwd_, fft_in_.data(), fft_cpx_.data());
            for (int k = 0; k < BINS; ++k) {
                const float gain = mask[static_cast<size_t>(k) * FRAMES + t];
                fft_cpx_[k].r *= gain;
                fft_cpx_[k].i *= gain;
            }
            fft_cpx_[BINS].r = 0.0f;
            fft_cpx_[BINS].i = 0.0f;
            kiss_fftri(inv_, fft_cpx_.data(), fft_in_.data());

            const int start = (t + 3) * HOP;
            double* dst = ola_.data() + static_cast<size_t>(start) * ch_count + ch;
            for (int i = 0; i < N_FFT; ++i) {
                const float frame =
                        static_cast<float>(static_cast<double>(fft_in_[i]) * kInvN) * window_[i];
                dst[static_cast<size_t>(i) * ch_count] += frame;
                if (t >= FRAMES - 3) {
                    prev_frames_[((static_cast<size_t>(t - (FRAMES - 3)) * ch_count) + ch) * N_FFT + i] =
                            frame;
                }
            }
        }
    }

    // 4. Normalise by the summed squared windows and extract [HISTORY, HISTORY + BLOCK).
    for (int ch = 0; ch < ch_count; ++ch) {
        const double* src = ola_.data() + ch;
        for (int n = HISTORY; n < HISTORY + BLOCK; ++n) {
            const double den = static_cast<double>(denom_[n]);
            const double value = src[static_cast<size_t>(n) * ch_count];
            out[static_cast<size_t>(n - HISTORY) * ch_count + ch] =
                    static_cast<float>(den > 1e-12 ? value / den : 0.0);
        }
    }

    // 5. History for the next block.
    std::memcpy(history_.data(),
                scratch_.data() + static_cast<size_t>(HISTORY + BLOCK - HISTORY) * ch_count,
                history_.size() * sizeof(float));
}

}  // namespace sing
