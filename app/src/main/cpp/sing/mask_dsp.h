#pragma once

#include <vector>
#include "kiss_fft.h"
#include "kiss_fftr.h"

namespace sing {

/**
 * Multi-channel vocal-mask applier for the Dolby Atmos path.
 *
 * Band-SCNet only understands stereo, but an E-AC-3 JOC stream decodes to 7.1.4
 * PCM (12 channels) where the vocal lives in several channels and objects. This
 * class takes the vocal/input ratio the model produced for the stereo downmix
 * (the same 48 kHz / FFT 2048 / hop 512 grid the model runs on) and applies it to
 * **every** channel: the result is that channel's vocal component, which the
 * mixer subtracts at playback time. Nothing about the spatial layout changes.
 *
 * Mask layout matches the model tensor: `index = bin * FRAMES + frame`.
 * Time alignment matches BandscnetDsp: one call consumes BLOCK samples and
 * returns the samples covering [start - HISTORY, start - HISTORY + BLOCK), so the
 * caller keeps the same read cursor as the stereo path.
 */
class MaskDsp {
public:
    static constexpr int N_FFT = 2048;
    static constexpr int HOP = 512;
    static constexpr int FRAMES = 8;
    static constexpr int BINS = 1024;
    static constexpr int HISTORY = 1536;
    static constexpr int BLOCK = HOP * FRAMES;                      // 4096
    static constexpr int MASK_SIZE = BINS * FRAMES;                 // 8192
    static constexpr int OLA_LEN = (FRAMES + 3 - 1) * HOP + N_FFT;  // 7168

    explicit MaskDsp(int channels);
    ~MaskDsp();

    MaskDsp(const MaskDsp&) = delete;
    MaskDsp& operator=(const MaskDsp&) = delete;

    int channels() const { return channels_; }

    /** Zero the analysis history and the previous-frame synthesis cache. */
    void reset();

    /**
     * Interleaved PCM [BLOCK * channels] -> the vocal component of every channel.
     * `mask` is [MASK_SIZE] in [0, 1]; `out` may not alias `pcm`.
     */
    void apply(const float* pcm, const float* mask, float* out);

private:
    const int channels_;
    kiss_fftr_cfg fwd_ = nullptr;
    kiss_fftr_cfg inv_ = nullptr;

    std::vector<float> window_;       // N_FFT
    std::vector<float> denom_;        // OLA_LEN
    std::vector<float> history_;      // HISTORY * channels
    std::vector<float> prev_frames_;  // 3 * channels * N_FFT
    std::vector<double> ola_;         // OLA_LEN * channels
    std::vector<float> scratch_;      // (HISTORY + BLOCK) * channels
    std::vector<float> fft_in_;       // N_FFT
    std::vector<kiss_fft_cpx> fft_cpx_;  // N_FFT/2 + 1
};

}  // namespace sing
