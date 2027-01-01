// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.testing.hermetic;

import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * JVM {@code -javaagent} attached to Gradle {@code Test} workers to enforce network hermeticity.
 *
 * <p>Appends the bootstrap guard jar, grants {@code java.base} read access to its unnamed module,
 * installs a loopback-only {@link ProxySelector}, and instruments {@code sun.nio.ch.Net} and
 * {@code sun.nio.ch.DatagramChannelImpl} so every TCP, UDP, and multicast operation passes through
 * {@link HermeticTestGuard}.
 */
public final class HermeticTestAgent {
    private static final String GUARD_OWNER = "com/tinkernorth/dish/testing/hermetic/HermeticTestGuard";
    private static final String NET_INTERNAL = "sun/nio/ch/Net";
    private static final String DATAGRAM_INTERNAL = "sun/nio/ch/DatagramChannelImpl";

    private HermeticTestAgent() {}

    public static void premain(String agentArgs, Instrumentation instrumentation)
        throws IOException, ClassNotFoundException, UnmodifiableClassException {
        if (agentArgs == null || agentArgs.isBlank()) {
            throw new IllegalArgumentException(
                "HermeticTestAgent requires the path to hermetic-guard-boot.jar as agentArgs."
            );
        }
        instrumentation.appendToBootstrapClassLoaderSearch(new JarFile(agentArgs.trim()));
        Class<?> guardClass =
            Class.forName("com.tinkernorth.dish.testing.hermetic.HermeticTestGuard", false, null);
        instrumentation.redefineModule(
            Object.class.getModule(),
            Set.of(guardClass.getModule()),
            Map.of(),
            Map.of(),
            Set.of(),
            Map.of()
        );
        ProxySelector.setDefault(new HermeticProxySelector());
        instrumentation.addTransformer(new SocketGuardTransformer(), true);

        List<Class<?>> loadedTargets = new ArrayList<>(2);
        for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
            String name = loaded.getName();
            if ((name.equals("sun.nio.ch.Net") || name.equals("sun.nio.ch.DatagramChannelImpl"))
                && instrumentation.isModifiableClass(loaded)) {
                loadedTargets.add(loaded);
            }
        }
        if (!loadedTargets.isEmpty()) {
            instrumentation.retransformClasses(loadedTargets.toArray(new Class<?>[0]));
        }
    }

    private static final class HermeticProxySelector extends ProxySelector {
        @Override
        public List<Proxy> select(URI uri) {
            HermeticTestGuard.checkProxyUri(uri);
            return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // No-op: only loopback NO_PROXY connections are ever permitted.
        }
    }

    private static final class SocketGuardTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (!NET_INTERNAL.equals(className) && !DATAGRAM_INTERNAL.equals(className)) {
                return null;
            }
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            ClassVisitor visitor =
                NET_INTERNAL.equals(className)
                    ? new NetClassVisitor(writer)
                    : new DatagramChannelClassVisitor(writer);
            reader.accept(visitor, 0);
            return writer.toByteArray();
        }
    }

    private static final class NetClassVisitor extends ClassVisitor {
        NetClassVisitor(ClassVisitor delegate) {
            super(Opcodes.ASM9, delegate);
        }

        @Override
        public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions
        ) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ("bind".equals(name)
                && "(Ljava/net/ProtocolFamily;Ljava/io/FileDescriptor;Ljava/net/InetAddress;I)V"
                    .equals(descriptor)) {
                return new EntryGuardMethodVisitor(mv, "checkBind", "(Ljava/net/InetAddress;I)V", 2, 3);
            }
            if ("connect".equals(name)
                && "(Ljava/net/ProtocolFamily;Ljava/io/FileDescriptor;Ljava/net/InetAddress;I)I"
                    .equals(descriptor)) {
                return new EntryGuardMethodVisitor(
                    mv, "checkConnect", "(Ljava/net/InetAddress;I)V", 2, 3
                );
            }
            return mv;
        }
    }

    private static final class DatagramChannelClassVisitor extends ClassVisitor {
        DatagramChannelClassVisitor(ClassVisitor delegate) {
            super(Opcodes.ASM9, delegate);
        }

        @Override
        public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions
        ) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ("blockingSend".equals(name) && "(Ljava/net/DatagramPacket;)V".equals(descriptor)) {
                return new SingleObjectGuardMethodVisitor(
                    mv, "checkSendPacket", "(Ljava/net/DatagramPacket;)V", 1
                );
            }
            if ("send".equals(name)
                && "(Ljava/nio/ByteBuffer;Ljava/net/SocketAddress;)I".equals(descriptor)) {
                return new SingleObjectGuardMethodVisitor(
                    mv, "checkSend", "(Ljava/net/SocketAddress;)V", 2
                );
            }
            if ("innerJoin".equals(name)
                && "(Ljava/net/InetAddress;Ljava/net/NetworkInterface;Ljava/net/InetAddress;)Ljava/nio/channels/MembershipKey;"
                    .equals(descriptor)) {
                return new SingleObjectGuardMethodVisitor(
                    mv, "checkMulticastJoin", "(Ljava/net/InetAddress;)V", 1
                );
            }
            return mv;
        }
    }

    private static final class EntryGuardMethodVisitor extends MethodVisitor {
        private final String guardMethod;
        private final String guardDescriptor;
        private final int addressSlot;
        private final int portSlot;

        EntryGuardMethodVisitor(
            MethodVisitor delegate,
            String guardMethod,
            String guardDescriptor,
            int addressSlot,
            int portSlot
        ) {
            super(Opcodes.ASM9, delegate);
            this.guardMethod = guardMethod;
            this.guardDescriptor = guardDescriptor;
            this.addressSlot = addressSlot;
            this.portSlot = portSlot;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, addressSlot);
            mv.visitVarInsn(Opcodes.ILOAD, portSlot);
            mv.visitMethodInsn(
                Opcodes.INVOKESTATIC, GUARD_OWNER, guardMethod, guardDescriptor, false
            );
        }
    }

    private static final class SingleObjectGuardMethodVisitor extends MethodVisitor {
        private final String guardMethod;
        private final String guardDescriptor;
        private final int argSlot;

        SingleObjectGuardMethodVisitor(
            MethodVisitor delegate, String guardMethod, String guardDescriptor, int argSlot
        ) {
            super(Opcodes.ASM9, delegate);
            this.guardMethod = guardMethod;
            this.guardDescriptor = guardDescriptor;
            this.argSlot = argSlot;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, argSlot);
            mv.visitMethodInsn(
                Opcodes.INVOKESTATIC, GUARD_OWNER, guardMethod, guardDescriptor, false
            );
        }
    }
}
