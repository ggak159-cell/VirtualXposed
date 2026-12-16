LOCAL_PATH := $(call my-dir)
MAIN_LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := va++
LOCAL_CFLAGS := -Wno-error=format-security -Wno-error -fpermissive -DLOG_TAG=\"VA++\"
LOCAL_CFLAGS += -fno-rtti -fno-exceptions
LOCAL_C_INCLUDES := $(MAIN_LOCAL_PATH)
LOCAL_C_INCLUDES += $(MAIN_LOCAL_PATH)/Foundation
LOCAL_C_INCLUDES += $(MAIN_LOCAL_PATH)/Jni
LOCAL_SRC_FILES := Jni/VAJni.cpp \
                   Foundation/IOUniformer.cpp \
                   Foundation/VMPatch.cpp \
                   Foundation/SymbolFinder.cpp \
                   Foundation/Path.cpp \
                   Foundation/SandboxFs.cpp

LOCAL_C_INCLUDES += $(MAIN_LOCAL_PATH)/third_party/dobby/include

LOCAL_STATIC_LIBRARIES := fb dobby_static

LOCAL_LDLIBS := -llog -latomic
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)

include $(MAIN_LOCAL_PATH)/fb/Android.mk
include $(MAIN_LOCAL_PATH)/third_party/dobby/Android.mk
include $(MAIN_LOCAL_PATH)/third_party/xdl/Android.mk
include $(MAIN_LOCAL_PATH)/third_party/dex_builder/Android.mk
include $(MAIN_LOCAL_PATH)/lsplant/Android.mk
