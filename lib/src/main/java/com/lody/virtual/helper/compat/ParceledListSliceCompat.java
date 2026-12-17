package com.lody.virtual.helper.compat;

import java.lang.reflect.Method;
import java.util.List;

import mirror.android.content.pm.ParceledListSlice;
import mirror.android.content.pm.ParceledListSliceJBMR2;

/**
 * @author Lody
 *
 */
public class ParceledListSliceCompat {

	public static boolean isReturnParceledListSlice(Method method) {
		return method != null && method.getReturnType() == ParceledListSlice.TYPE;
	}

	@SuppressWarnings("unchecked")
	public static <T> List<T> getList(Object slice) {
		if (slice == null) {
			return null;
		}
		if (slice instanceof List) {
			return (List<T>) slice;
		}
		if (ParceledListSlice.getList != null) {
			return (List<T>) ParceledListSlice.getList.call(slice);
		}
		try {
			return com.lody.virtual.helper.utils.Reflect.on(slice).call("getList").get();
		} catch (Throwable ignored) {
			return null;
		}
	}

	public static Object create(List list) {
		if (ParceledListSliceJBMR2.ctor != null) {
			return ParceledListSliceJBMR2.ctor.newInstance(list);
		} else if (ParceledListSlice.ctor != null) {
			Object slice = ParceledListSlice.ctor.newInstance();
			if (slice != null) {
				if (ParceledListSlice.append != null && list != null) {
					for (Object item : list) {
						ParceledListSlice.append.call(slice, item);
					}
				}
				if (ParceledListSlice.setLastSlice != null) {
					ParceledListSlice.setLastSlice.call(slice, true);
				}
			}
			return slice;
		}
		return null;
	}

}
