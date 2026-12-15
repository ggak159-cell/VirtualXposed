LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := vx_lsplant
LOCAL_SRC_FILES := lsplant.cc vx_lsplant_jni.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/include $(LOCAL_PATH) $(LOCAL_PATH)/../third_party $(LOCAL_PATH)/../third_party/parallel_hashmap $(LOCAL_PATH)/../third_party/dex_builder/include $(LOCAL_PATH)/../third_party/xdl $(LOCAL_PATH)/../third_party/xdl/include $(LOCAL_PATH)/../third_party/dobby/include
LOCAL_CPPFLAGS := -std=c++23 -frtti -fexceptions -Wall -Wno-unused-parameter -Wno-gnu-string-literal-operator-template -Wno-unknown-pragmas
LOCAL_STATIC_LIBRARIES := dex_builder_static xdl_static dobby_static
LOCAL_LDLIBS := -llog -latomic -lz
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
