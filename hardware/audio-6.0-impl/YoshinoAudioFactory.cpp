/*
 * Copyright (C) 2026 The LineageOS Project
 *
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "AudioHALYoshino"

#include <dlfcn.h>

#include <android/hardware/audio/6.0/IDevice.h>
#include <android/hardware/audio/6.0/IDevicesFactory.h>
#include <android/hardware/audio/6.0/IPrimaryDevice.h>
#include <android/hardware/audio/6.0/IStreamIn.h>
#include <android/hardware/audio/6.0/IStreamOut.h>
#include <log/log.h>

namespace {

using ::android::sp;
using ::android::hardware::hidl_bitfield;
using ::android::hardware::hidl_handle;
using ::android::hardware::hidl_string;
using ::android::hardware::hidl_vec;
using ::android::hardware::Return;
using ::android::hardware::Void;
using ::android::hardware::audio::common::V6_0::AudioChannelMask;
using ::android::hardware::audio::common::V6_0::AudioConfig;
using ::android::hardware::audio::common::V6_0::AudioFormat;
using ::android::hardware::audio::common::V6_0::AudioInputFlag;
using ::android::hardware::audio::common::V6_0::AudioMode;
using ::android::hardware::audio::common::V6_0::AudioOutputFlag;
using ::android::hardware::audio::common::V6_0::AudioPort;
using ::android::hardware::audio::common::V6_0::AudioPortConfig;
using ::android::hardware::audio::common::V6_0::DeviceAddress;
using ::android::hardware::audio::common::V6_0::SinkMetadata;
using ::android::hardware::audio::common::V6_0::SourceMetadata;
using ::android::hardware::audio::V6_0::IDevice;
using ::android::hardware::audio::V6_0::IDevicesFactory;
using ::android::hardware::audio::V6_0::IPrimaryDevice;
using ::android::hardware::audio::V6_0::IStreamIn;
using ::android::hardware::audio::V6_0::MicrophoneDirection;
using ::android::hardware::audio::V6_0::ParameterValue;
using ::android::hardware::audio::V6_0::Result;

#ifdef __LP64__
constexpr const char* kStockAudioImplPath =
        "/vendor/lib64/hw/libaudio_6_0_impl_stock.so";
#else
constexpr const char* kStockAudioImplPath =
        "/vendor/lib/hw/libaudio_6_0_impl_stock.so";
#endif

/*
 * Stock Sony Pie (API 28) audio.primary.msm8998.so implements the pre-Q
 * struct audio_stream_in (0x5c bytes) without set_microphone_direction (+0x5c)
 * or set_microphone_field_dimension (+0x60). Reading those offsets accesses
 * private stream_in data (e.g. standby == 1) and causes audio@6.0-impl to jump
 * to an invalid address (SIGSEGV) when camcorder apps such as Sony Camera
 * start video recording.
 */
class YoshinoStreamIn final : public IStreamIn {
  public:
    explicit YoshinoStreamIn(const sp<IStreamIn>& impl) : mImpl(impl) {}

    // IStream methods
    Return<uint64_t> getFrameSize() override { return mImpl->getFrameSize(); }
    Return<uint64_t> getFrameCount() override { return mImpl->getFrameCount(); }
    Return<uint64_t> getBufferSize() override { return mImpl->getBufferSize(); }
    Return<uint32_t> getSampleRate() override { return mImpl->getSampleRate(); }
    Return<void> getSupportedSampleRates(AudioFormat format,
                                         getSupportedSampleRates_cb _hidl_cb) override {
        return mImpl->getSupportedSampleRates(format, _hidl_cb);
    }
    Return<Result> setSampleRate(uint32_t sampleRateHz) override {
        return mImpl->setSampleRate(sampleRateHz);
    }
    Return<hidl_bitfield<AudioChannelMask>> getChannelMask() override {
        return mImpl->getChannelMask();
    }
    Return<void> getSupportedChannelMasks(AudioFormat format,
                                          getSupportedChannelMasks_cb _hidl_cb) override {
        return mImpl->getSupportedChannelMasks(format, _hidl_cb);
    }
    Return<Result> setChannelMask(hidl_bitfield<AudioChannelMask> mask) override {
        return mImpl->setChannelMask(mask);
    }
    Return<AudioFormat> getFormat() override { return mImpl->getFormat(); }
    Return<void> getSupportedFormats(getSupportedFormats_cb _hidl_cb) override {
        return mImpl->getSupportedFormats(_hidl_cb);
    }
    Return<Result> setFormat(AudioFormat format) override { return mImpl->setFormat(format); }
    Return<void> getAudioProperties(getAudioProperties_cb _hidl_cb) override {
        return mImpl->getAudioProperties(_hidl_cb);
    }
    Return<Result> addEffect(uint64_t effectId) override { return mImpl->addEffect(effectId); }
    Return<Result> removeEffect(uint64_t effectId) override {
        return mImpl->removeEffect(effectId);
    }
    Return<Result> standby() override { return mImpl->standby(); }
    Return<void> getDevices(getDevices_cb _hidl_cb) override {
        return mImpl->getDevices(_hidl_cb);
    }
    Return<Result> setDevices(const hidl_vec<DeviceAddress>& devices) override {
        return mImpl->setDevices(devices);
    }
    Return<Result> setHwAvSync(uint32_t hwAvSync) override {
        return mImpl->setHwAvSync(hwAvSync);
    }
    Return<void> getParameters(const hidl_vec<ParameterValue>& context,
                               const hidl_vec<hidl_string>& keys,
                               getParameters_cb _hidl_cb) override {
        return mImpl->getParameters(context, keys, _hidl_cb);
    }
    Return<Result> setParameters(const hidl_vec<ParameterValue>& context,
                                 const hidl_vec<ParameterValue>& parameters) override {
        return mImpl->setParameters(context, parameters);
    }
    Return<Result> start() override { return mImpl->start(); }
    Return<Result> stop() override { return mImpl->stop(); }
    Return<void> createMmapBuffer(int32_t minSizeFrames,
                                  createMmapBuffer_cb _hidl_cb) override {
        return mImpl->createMmapBuffer(minSizeFrames, _hidl_cb);
    }
    Return<void> getMmapPosition(getMmapPosition_cb _hidl_cb) override {
        return mImpl->getMmapPosition(_hidl_cb);
    }
    Return<Result> close() override { return mImpl->close(); }
    Return<void> debug(const hidl_handle& fd, const hidl_vec<hidl_string>& options) override {
        return mImpl->debug(fd, options);
    }

    // IStreamIn methods
    Return<void> getAudioSource(getAudioSource_cb _hidl_cb) override {
        return mImpl->getAudioSource(_hidl_cb);
    }
    Return<Result> setGain(float gain) override { return mImpl->setGain(gain); }
    Return<void> updateSinkMetadata(const SinkMetadata& sinkMetadata) override {
        return mImpl->updateSinkMetadata(sinkMetadata);
    }
    Return<void> prepareForReading(uint32_t frameSize, uint32_t framesCount,
                                   prepareForReading_cb _hidl_cb) override {
        return mImpl->prepareForReading(frameSize, framesCount, _hidl_cb);
    }
    Return<uint32_t> getInputFramesLost() override { return mImpl->getInputFramesLost(); }
    Return<void> getCapturePosition(getCapturePosition_cb _hidl_cb) override {
        return mImpl->getCapturePosition(_hidl_cb);
    }
    Return<void> getActiveMicrophones(getActiveMicrophones_cb _hidl_cb) override {
        return mImpl->getActiveMicrophones(_hidl_cb);
    }
    Return<Result> setMicrophoneDirection(MicrophoneDirection /* direction */) override {
        return Result::NOT_SUPPORTED;
    }
    Return<Result> setMicrophoneFieldDimension(float /* zoom */) override {
        return Result::NOT_SUPPORTED;
    }

  private:
    sp<IStreamIn> mImpl;
};

class YoshinoDevice final : public IDevice {
  public:
    explicit YoshinoDevice(const sp<IDevice>& impl) : mImpl(impl) {}

    Return<Result> initCheck() override { return mImpl->initCheck(); }
    Return<Result> setMasterVolume(float volume) override {
        return mImpl->setMasterVolume(volume);
    }
    Return<void> getMasterVolume(getMasterVolume_cb _hidl_cb) override {
        return mImpl->getMasterVolume(_hidl_cb);
    }
    Return<Result> setMicMute(bool mute) override { return mImpl->setMicMute(mute); }
    Return<void> getMicMute(getMicMute_cb _hidl_cb) override {
        return mImpl->getMicMute(_hidl_cb);
    }
    Return<Result> setMasterMute(bool mute) override { return mImpl->setMasterMute(mute); }
    Return<void> getMasterMute(getMasterMute_cb _hidl_cb) override {
        return mImpl->getMasterMute(_hidl_cb);
    }
    Return<void> getInputBufferSize(const AudioConfig& config,
                                    getInputBufferSize_cb _hidl_cb) override {
        return mImpl->getInputBufferSize(config, _hidl_cb);
    }
    Return<void> openOutputStream(int32_t ioHandle, const DeviceAddress& device,
                                  const AudioConfig& config,
                                  hidl_bitfield<AudioOutputFlag> flags,
                                  const SourceMetadata& sourceMetadata,
                                  openOutputStream_cb _hidl_cb) override {
        return mImpl->openOutputStream(ioHandle, device, config, flags, sourceMetadata, _hidl_cb);
    }
    Return<void> openInputStream(int32_t ioHandle, const DeviceAddress& device,
                                 const AudioConfig& config,
                                 hidl_bitfield<AudioInputFlag> flags,
                                 const SinkMetadata& sinkMetadata,
                                 openInputStream_cb _hidl_cb) override {
        return mImpl->openInputStream(
                ioHandle, device, config, flags, sinkMetadata,
                [&_hidl_cb](Result retval, const sp<IStreamIn>& inStream,
                            const AudioConfig& suggestedConfig) {
                    if (retval == Result::OK && inStream != nullptr) {
                        _hidl_cb(retval, new YoshinoStreamIn(inStream), suggestedConfig);
                    } else {
                        _hidl_cb(retval, inStream, suggestedConfig);
                    }
                });
    }
    Return<bool> supportsAudioPatches() override { return mImpl->supportsAudioPatches(); }
    Return<void> createAudioPatch(const hidl_vec<AudioPortConfig>& sources,
                                  const hidl_vec<AudioPortConfig>& sinks,
                                  createAudioPatch_cb _hidl_cb) override {
        return mImpl->createAudioPatch(sources, sinks, _hidl_cb);
    }
    Return<void> updateAudioPatch(int32_t previousPatch,
                                  const hidl_vec<AudioPortConfig>& sources,
                                  const hidl_vec<AudioPortConfig>& sinks,
                                  updateAudioPatch_cb _hidl_cb) override {
        return mImpl->updateAudioPatch(previousPatch, sources, sinks, _hidl_cb);
    }
    Return<Result> releaseAudioPatch(int32_t patch) override {
        return mImpl->releaseAudioPatch(patch);
    }
    Return<void> getAudioPort(const AudioPort& port, getAudioPort_cb _hidl_cb) override {
        return mImpl->getAudioPort(port, _hidl_cb);
    }
    Return<Result> setAudioPortConfig(const AudioPortConfig& config) override {
        return mImpl->setAudioPortConfig(config);
    }
    Return<void> getHwAvSync(getHwAvSync_cb _hidl_cb) override {
        return mImpl->getHwAvSync(_hidl_cb);
    }
    Return<Result> setScreenState(bool turnedOn) override {
        return mImpl->setScreenState(turnedOn);
    }
    Return<void> getParameters(const hidl_vec<ParameterValue>& context,
                               const hidl_vec<hidl_string>& keys,
                               getParameters_cb _hidl_cb) override {
        return mImpl->getParameters(context, keys, _hidl_cb);
    }
    Return<Result> setParameters(const hidl_vec<ParameterValue>& context,
                                 const hidl_vec<ParameterValue>& parameters) override {
        return mImpl->setParameters(context, parameters);
    }
    Return<void> getMicrophones(getMicrophones_cb _hidl_cb) override {
        return mImpl->getMicrophones(_hidl_cb);
    }
    Return<Result> setConnectedState(const DeviceAddress& address, bool connected) override {
        return mImpl->setConnectedState(address, connected);
    }
    Return<Result> close() override { return mImpl->close(); }
    Return<Result> addDeviceEffect(int32_t device, uint64_t effectId) override {
        return mImpl->addDeviceEffect(device, effectId);
    }
    Return<Result> removeDeviceEffect(int32_t device, uint64_t effectId) override {
        return mImpl->removeDeviceEffect(device, effectId);
    }
    Return<void> debug(const hidl_handle& fd, const hidl_vec<hidl_string>& options) override {
        return mImpl->debug(fd, options);
    }

  private:
    sp<IDevice> mImpl;
};

class YoshinoPrimaryDevice final : public IPrimaryDevice {
  public:
    explicit YoshinoPrimaryDevice(const sp<IPrimaryDevice>& impl) : mImpl(impl) {}

    // IDevice methods
    Return<Result> initCheck() override { return mImpl->initCheck(); }
    Return<Result> setMasterVolume(float volume) override {
        return mImpl->setMasterVolume(volume);
    }
    Return<void> getMasterVolume(getMasterVolume_cb _hidl_cb) override {
        return mImpl->getMasterVolume(_hidl_cb);
    }
    Return<Result> setMicMute(bool mute) override { return mImpl->setMicMute(mute); }
    Return<void> getMicMute(getMicMute_cb _hidl_cb) override {
        return mImpl->getMicMute(_hidl_cb);
    }
    Return<Result> setMasterMute(bool mute) override { return mImpl->setMasterMute(mute); }
    Return<void> getMasterMute(getMasterMute_cb _hidl_cb) override {
        return mImpl->getMasterMute(_hidl_cb);
    }
    Return<void> getInputBufferSize(const AudioConfig& config,
                                    getInputBufferSize_cb _hidl_cb) override {
        return mImpl->getInputBufferSize(config, _hidl_cb);
    }
    Return<void> openOutputStream(int32_t ioHandle, const DeviceAddress& device,
                                  const AudioConfig& config,
                                  hidl_bitfield<AudioOutputFlag> flags,
                                  const SourceMetadata& sourceMetadata,
                                  openOutputStream_cb _hidl_cb) override {
        return mImpl->openOutputStream(ioHandle, device, config, flags, sourceMetadata, _hidl_cb);
    }
    Return<void> openInputStream(int32_t ioHandle, const DeviceAddress& device,
                                 const AudioConfig& config,
                                 hidl_bitfield<AudioInputFlag> flags,
                                 const SinkMetadata& sinkMetadata,
                                 openInputStream_cb _hidl_cb) override {
        return mImpl->openInputStream(
                ioHandle, device, config, flags, sinkMetadata,
                [&_hidl_cb](Result retval, const sp<IStreamIn>& inStream,
                            const AudioConfig& suggestedConfig) {
                    if (retval == Result::OK && inStream != nullptr) {
                        _hidl_cb(retval, new YoshinoStreamIn(inStream), suggestedConfig);
                    } else {
                        _hidl_cb(retval, inStream, suggestedConfig);
                    }
                });
    }
    Return<bool> supportsAudioPatches() override { return mImpl->supportsAudioPatches(); }
    Return<void> createAudioPatch(const hidl_vec<AudioPortConfig>& sources,
                                  const hidl_vec<AudioPortConfig>& sinks,
                                  createAudioPatch_cb _hidl_cb) override {
        return mImpl->createAudioPatch(sources, sinks, _hidl_cb);
    }
    Return<void> updateAudioPatch(int32_t previousPatch,
                                  const hidl_vec<AudioPortConfig>& sources,
                                  const hidl_vec<AudioPortConfig>& sinks,
                                  updateAudioPatch_cb _hidl_cb) override {
        return mImpl->updateAudioPatch(previousPatch, sources, sinks, _hidl_cb);
    }
    Return<Result> releaseAudioPatch(int32_t patch) override {
        return mImpl->releaseAudioPatch(patch);
    }
    Return<void> getAudioPort(const AudioPort& port, getAudioPort_cb _hidl_cb) override {
        return mImpl->getAudioPort(port, _hidl_cb);
    }
    Return<Result> setAudioPortConfig(const AudioPortConfig& config) override {
        return mImpl->setAudioPortConfig(config);
    }
    Return<void> getHwAvSync(getHwAvSync_cb _hidl_cb) override {
        return mImpl->getHwAvSync(_hidl_cb);
    }
    Return<Result> setScreenState(bool turnedOn) override {
        return mImpl->setScreenState(turnedOn);
    }
    Return<void> getParameters(const hidl_vec<ParameterValue>& context,
                               const hidl_vec<hidl_string>& keys,
                               getParameters_cb _hidl_cb) override {
        return mImpl->getParameters(context, keys, _hidl_cb);
    }
    Return<Result> setParameters(const hidl_vec<ParameterValue>& context,
                                 const hidl_vec<ParameterValue>& parameters) override {
        return mImpl->setParameters(context, parameters);
    }
    Return<void> getMicrophones(getMicrophones_cb _hidl_cb) override {
        return mImpl->getMicrophones(_hidl_cb);
    }
    Return<Result> setConnectedState(const DeviceAddress& address, bool connected) override {
        return mImpl->setConnectedState(address, connected);
    }
    Return<Result> close() override { return mImpl->close(); }
    Return<Result> addDeviceEffect(int32_t device, uint64_t effectId) override {
        return mImpl->addDeviceEffect(device, effectId);
    }
    Return<Result> removeDeviceEffect(int32_t device, uint64_t effectId) override {
        return mImpl->removeDeviceEffect(device, effectId);
    }
    Return<void> debug(const hidl_handle& fd, const hidl_vec<hidl_string>& options) override {
        return mImpl->debug(fd, options);
    }

    // IPrimaryDevice methods
    Return<Result> setVoiceVolume(float volume) override { return mImpl->setVoiceVolume(volume); }
    Return<Result> setMode(AudioMode mode) override { return mImpl->setMode(mode); }
    Return<Result> setBtScoHeadsetDebugName(const hidl_string& name) override {
        return mImpl->setBtScoHeadsetDebugName(name);
    }
    Return<void> getBtScoNrecEnabled(getBtScoNrecEnabled_cb _hidl_cb) override {
        return mImpl->getBtScoNrecEnabled(_hidl_cb);
    }
    Return<Result> setBtScoNrecEnabled(bool enabled) override {
        return mImpl->setBtScoNrecEnabled(enabled);
    }
    Return<void> getBtScoWidebandEnabled(getBtScoWidebandEnabled_cb _hidl_cb) override {
        return mImpl->getBtScoWidebandEnabled(_hidl_cb);
    }
    Return<Result> setBtScoWidebandEnabled(bool enabled) override {
        return mImpl->setBtScoWidebandEnabled(enabled);
    }
    Return<void> getBtHfpEnabled(getBtHfpEnabled_cb _hidl_cb) override {
        return mImpl->getBtHfpEnabled(_hidl_cb);
    }
    Return<Result> setBtHfpEnabled(bool enabled) override {
        return mImpl->setBtHfpEnabled(enabled);
    }
    Return<Result> setBtHfpSampleRate(uint32_t sampleRateHz) override {
        return mImpl->setBtHfpSampleRate(sampleRateHz);
    }
    Return<Result> setBtHfpVolume(float volume) override { return mImpl->setBtHfpVolume(volume); }
    Return<void> getTtyMode(getTtyMode_cb _hidl_cb) override {
        return mImpl->getTtyMode(_hidl_cb);
    }
    Return<Result> setTtyMode(TtyMode mode) override { return mImpl->setTtyMode(mode); }
    Return<void> getHacEnabled(getHacEnabled_cb _hidl_cb) override {
        return mImpl->getHacEnabled(_hidl_cb);
    }
    Return<Result> setHacEnabled(bool enabled) override { return mImpl->setHacEnabled(enabled); }
    Return<Result> updateRotation(Rotation rotation) override {
        return mImpl->updateRotation(rotation);
    }

  private:
    sp<IPrimaryDevice> mImpl;
};

class YoshinoDevicesFactory final : public IDevicesFactory {
  public:
    explicit YoshinoDevicesFactory(const sp<IDevicesFactory>& impl) : mImpl(impl) {}

    Return<void> openDevice(const hidl_string& device, openDevice_cb _hidl_cb) override {
        return mImpl->openDevice(
                device, [&_hidl_cb](Result retval, const sp<IDevice>& result) {
                    if (retval == Result::OK && result != nullptr) {
                        _hidl_cb(retval, new YoshinoDevice(result));
                    } else {
                        _hidl_cb(retval, result);
                    }
                });
    }

    Return<void> openPrimaryDevice(openPrimaryDevice_cb _hidl_cb) override {
        return mImpl->openPrimaryDevice(
                [&_hidl_cb](Result retval, const sp<IPrimaryDevice>& result) {
                    if (retval == Result::OK && result != nullptr) {
                        _hidl_cb(retval, new YoshinoPrimaryDevice(result));
                    } else {
                        _hidl_cb(retval, result);
                    }
                });
    }

    Return<void> debug(const hidl_handle& fd, const hidl_vec<hidl_string>& options) override {
        return mImpl->debug(fd, options);
    }

  private:
    sp<IDevicesFactory> mImpl;
};

}  // namespace

extern "C" IDevicesFactory* HIDL_FETCH_IDevicesFactory(const char* name) {
    using FetchFn = IDevicesFactory* (*)(const char*);
    static void* handle = dlopen(kStockAudioImplPath, RTLD_NOW);
    if (handle == nullptr) {
        ALOGE("Failed to dlopen %s: %s", kStockAudioImplPath, dlerror());
        return nullptr;
    }
    static FetchFn stockFetch =
            reinterpret_cast<FetchFn>(dlsym(handle, "HIDL_FETCH_IDevicesFactory"));
    if (stockFetch == nullptr) {
        ALOGE("Failed to resolve HIDL_FETCH_IDevicesFactory in %s: %s", kStockAudioImplPath,
              dlerror());
        return nullptr;
    }
    IDevicesFactory* raw = stockFetch(name);
    if (raw == nullptr) {
        return nullptr;
    }
    ALOGI("Loaded Yoshino audio@6.0 wrapper over %s (instance=%s)",
          kStockAudioImplPath, name ? name : "<null>");
    return new YoshinoDevicesFactory(sp<IDevicesFactory>(raw));
}
