// JNI bridge for the Band-SCNet streaming STFT front/back end.
//
// Ported from sing-for-android (https://github.com/22cms/sing-for-android, GPL-3.0),
// app/src/main/cpp/bandscnet_jni.cpp: only the Java symbols change (our package),
// the DSP contract is unchanged. See docs/sing-bandscnet-integration.md.

#include <jni.h>

#include "bandscnet_dsp.h"
#include "mask_dsp.h"

namespace {

/// The caller checks the Java array lengths, so a null handle is the only case to drop.
sing::BandscnetDsp* dspOf(jlong handle) {
    return reinterpret_cast<sing::BandscnetDsp*>(handle);
}

sing::MaskDsp* maskOf(jlong handle) {
    return reinterpret_cast<sing::MaskDsp*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_ljyh_mei_sing_BandscnetDsp_nativeCreate(JNIEnv* /*env*/, jobject /*thiz*/) {
    return reinterpret_cast<jlong>(new sing::BandscnetDsp());
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_BandscnetDsp_nativeDestroy(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    delete dspOf(handle);
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_BandscnetDsp_nativeReset(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    if (auto* dsp = dspOf(handle)) dsp->reset();
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_BandscnetDsp_nativeAnalyze(
        JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray pcm, jfloatArray tensor) {
    auto* dsp = dspOf(handle);
    if (dsp == nullptr || pcm == nullptr || tensor == nullptr) return;
    if (env->GetArrayLength(pcm) < sing::BandscnetDsp::BLOCK * 2 ||
        env->GetArrayLength(tensor) < sing::BandscnetDsp::INPUT_SIZE) {
        return;
    }
    jfloat* pcmData = env->GetFloatArrayElements(pcm, nullptr);
    if (pcmData == nullptr) return;
    jfloat* tensorData = env->GetFloatArrayElements(tensor, nullptr);
    if (tensorData == nullptr) {
        env->ReleaseFloatArrayElements(pcm, pcmData, JNI_ABORT);
        return;
    }
    dsp->analyze(pcmData, tensorData);
    env->ReleaseFloatArrayElements(pcm, pcmData, JNI_ABORT);
    env->ReleaseFloatArrayElements(tensor, tensorData, 0);
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_BandscnetDsp_nativeSynthesize(
        JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray tensor,
        jfloatArray vocals, jfloatArray accompaniment) {
    auto* dsp = dspOf(handle);
    if (dsp == nullptr || tensor == nullptr || vocals == nullptr) return;
    if (env->GetArrayLength(tensor) < sing::BandscnetDsp::OUTPUT_SIZE ||
        env->GetArrayLength(vocals) < sing::BandscnetDsp::BLOCK * 2) {
        return;
    }
    jfloat* tensorData = env->GetFloatArrayElements(tensor, nullptr);
    if (tensorData == nullptr) return;
    jfloat* vocalsData = env->GetFloatArrayElements(vocals, nullptr);
    if (vocalsData == nullptr) {
        env->ReleaseFloatArrayElements(tensor, tensorData, JNI_ABORT);
        return;
    }
    jfloat* accompanimentData = nullptr;
    if (accompaniment != nullptr &&
        env->GetArrayLength(accompaniment) >= sing::BandscnetDsp::BLOCK * 2) {
        accompanimentData = env->GetFloatArrayElements(accompaniment, nullptr);
    }
    dsp->synthesize(tensorData, vocalsData, accompanimentData);
    env->ReleaseFloatArrayElements(tensor, tensorData, JNI_ABORT);
    env->ReleaseFloatArrayElements(vocals, vocalsData, 0);
    if (accompanimentData != nullptr) {
        env->ReleaseFloatArrayElements(accompaniment, accompanimentData, 0);
    }
}

}  // extern "C"

// ---------------------------------------------------------------------------
// MaskDsp: applies the model's stereo vocal ratio to every channel of a
// multichannel (Dolby Atmos / E-AC-3 JOC) block. Same library, same FFT grid.
// ---------------------------------------------------------------------------

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_ljyh_mei_sing_MaskDsp_nativeCreate(JNIEnv* /*env*/, jobject /*thiz*/, jint channels) {
    if (channels <= 0) return 0;
    return reinterpret_cast<jlong>(new sing::MaskDsp(static_cast<int>(channels)));
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_MaskDsp_nativeDestroy(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    delete maskOf(handle);
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_MaskDsp_nativeReset(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    if (auto* dsp = maskOf(handle)) dsp->reset();
}

JNIEXPORT void JNICALL
Java_com_ljyh_mei_sing_MaskDsp_nativeApply(
        JNIEnv* env, jobject /*thiz*/, jlong handle, jfloatArray pcm, jfloatArray mask,
        jfloatArray out) {
    auto* dsp = maskOf(handle);
    if (dsp == nullptr || pcm == nullptr || mask == nullptr || out == nullptr) return;
    const jsize frames = static_cast<jsize>(sing::MaskDsp::BLOCK * dsp->channels());
    if (env->GetArrayLength(pcm) < frames || env->GetArrayLength(out) < frames ||
        env->GetArrayLength(mask) < sing::MaskDsp::MASK_SIZE) {
        return;
    }
    jfloat* pcmData = env->GetFloatArrayElements(pcm, nullptr);
    if (pcmData == nullptr) return;
    jfloat* maskData = env->GetFloatArrayElements(mask, nullptr);
    if (maskData == nullptr) {
        env->ReleaseFloatArrayElements(pcm, pcmData, JNI_ABORT);
        return;
    }
    jfloat* outData = env->GetFloatArrayElements(out, nullptr);
    if (outData == nullptr) {
        env->ReleaseFloatArrayElements(pcm, pcmData, JNI_ABORT);
        env->ReleaseFloatArrayElements(mask, maskData, JNI_ABORT);
        return;
    }
    dsp->apply(pcmData, maskData, outData);
    env->ReleaseFloatArrayElements(pcm, pcmData, JNI_ABORT);
    env->ReleaseFloatArrayElements(mask, maskData, JNI_ABORT);
    env->ReleaseFloatArrayElements(out, outData, 0);
}

}  // extern "C"
