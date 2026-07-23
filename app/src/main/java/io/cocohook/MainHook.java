package io.cocohook;

import android.annotation.SuppressLint;
import android.util.Base64;
import android.util.Log;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindField;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.FieldsMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.ClassData;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    static {
        System.loadLibrary("dexkit");
    }

    LSocket lSocket = new LSocket();
    volatile Object locoSocketInstance = null;
    volatile Object packetIdCounterInstance = null;
    volatile Method getPacketIdMethod = null;
    volatile Method sendPacketMethod = null;

    public MainHook() {
        try {
            lSocket.startServer(9920);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        lSocket.setMessageCallback((line) -> {
            try {
                Method sendMethod = sendPacketMethod;
                Method packetIdMethod = getPacketIdMethod;
                Object socketInstance = locoSocketInstance;
                Object counterInstance = packetIdCounterInstance;
                if (sendMethod == null || packetIdMethod == null || socketInstance == null || counterInstance == null) {
                    Log.d("LocoHook", "inject skipped: LOCO hook state is not ready");
                    return;
                }

                var packetId = (int) packetIdMethod.invoke(counterInstance);

                byte[] decoded = Base64.decode(line.strip(), Base64.DEFAULT);
                if (decoded.length < Integer.BYTES) {
                    Log.d("LocoHook", "inject skipped: packet is shorter than the packet id field");
                    return;
                }

                byte[] pidBytes = ByteBuffer.allocate(4)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(packetId)
                        .array();

                System.arraycopy(pidBytes, 0, decoded, 0, 4);
                Object sink = sendMethod.invoke(socketInstance, (Object) decoded);
                if (sink != null) {
                    try {
                        sink.getClass().getMethod("flush").invoke(sink);
                    } catch (Throwable flushError) {
                        Log.d("LocoHook", "flush failed: " + flushError);
                    }
                }
            } catch (Throwable e) {
                Log.d("LocoHook", e.toString());
            }
        });
    }

    private ClassData findLocoRes(DexKitBridge bridge) {
        List<ClassData> list = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .source("LocoRes.kt")
                        ))
                .stream()
                .filter((c) -> !c.getName().contains("$"))
                .collect(Collectors.toList());

        if (list.size() != 1) {
            throw new IllegalStateException("failed to find LocoRes");
        }

        return list.get(0);
    }

    @SuppressLint("NonUniqueDexKitData")
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        String packageName = lpparam.packageName;
        String apkPath = lpparam.appInfo.sourceDir;
        if (!packageName.equals("com.kakao.talk")) {
            return;
        }

        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {

            ClassData packetIdCounterClassData = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .source("LocoJob.kt")
                            .fields(FieldsMatcher.create()
                                    .add(FieldMatcher.create()
                                            .type(AtomicInteger.class)
                                            .modifiers(Modifier.PUBLIC | Modifier.STATIC | Modifier.FINAL)
                                    )
                            )
                            .methods(MethodsMatcher.create()
                                    .add(MethodMatcher.create()
                                            .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                            .returnType("int")
                                    )
                            )
                    )
            ).singleOrThrow(() -> new IllegalStateException("failed to find PacketIDCounter"));

            packetIdCounterInstance = packetIdCounterClassData.findField(FindField.create()
                            .matcher(FieldMatcher.create()
                                    .type(packetIdCounterClassData.getName())
                            )
                    ).singleOrThrow(() -> new IllegalStateException("failed to find PacketIDCounter.INSTANCE"))
                    .getFieldInstance(lpparam.classLoader)
                    .get(null);

            getPacketIdMethod = packetIdCounterClassData.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                    .returnType("int")
                            )
                    ).singleOrThrow(() -> new IllegalStateException("failed to find PacketIDCounter.getPacketId"))
                    .getMethodInstance(lpparam.classLoader);

            ClassData locoResClassData = findLocoRes(bridge);

            ClassData locoSocketClassData = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .source("LocoSocket.kt")
                            .methods(MethodsMatcher.create()
                                    .add(MethodMatcher.create()
                                            .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                            .addParamType("byte[]")
                                    ))
                    )).singleOrThrow(() -> new IllegalStateException("failed to find LocoSocket"));

            sendPacketMethod = locoSocketClassData.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .modifiers(Modifier.PUBLIC | Modifier.FINAL)
                                    .addParamType("byte[]")
                            )
                    ).singleOrThrow(() -> new IllegalStateException("failed to find LocoSocket.sendPacket"))
                    .getMethodInstance(lpparam.classLoader);


            var locoResConstructor = locoResClassData.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .paramCount(2))
                    ).singleOrThrow(() -> new IllegalStateException("failed to find LocoRes.<init>"))
                    .getConstructorInstance(lpparam.classLoader);

            var getLocoPacketBytes = Objects.requireNonNull(locoResClassData.getSuperClass())
                    .findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .paramCount(0)
                                    .returnType("byte[]")
                                    .modifiers(Modifier.PUBLIC | Modifier.FINAL)))
                    .first()
                    .getMethodInstance(lpparam.classLoader);

            XposedBridge.hookMethod(sendPacketMethod,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            super.afterHookedMethod(param);

                            locoSocketInstance = param.thisObject;

                            var sendData = (byte[]) param.args[0];
                            lSocket.broadcast("SEND:" + Base64.encodeToString(sendData, Base64.NO_WRAP));
                        }
                    }
            );

            XposedBridge.hookMethod(
                    locoResConstructor,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                            super.afterHookedMethod(param);

                            if (!Marker.isMarked(param.args[0])) {
                                Marker.mark(param.args[0]);

                                var recvData = (byte[]) getLocoPacketBytes.invoke(param.thisObject);
                                lSocket.broadcast("RECV:" + Base64.encodeToString(recvData, Base64.NO_WRAP));
                            }
                        }
                    }
            );
        }
    }
}
