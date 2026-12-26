package io.github.opencubicchunks.cubicchunks.core.network;

import static org.junit.Assert.assertSame;

import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;

/**
 * A dedicated server registers the cube packet's handler, and it has none of the game's client classes. The handler
 * and what it holds tile entities in must link there.
 */
public class TestPacketCubesOnServer {

    @Test public void theHandlerLinksWithoutClientClasses() throws Exception {
        String name = PacketCubes.Handler.class.getName();
        String held = HeldTileEntities.class.getName();
        ClassLoader server = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String wanted, boolean resolve) throws ClassNotFoundException {
                if (wanted.startsWith("net.minecraft.client.")) {
                    throw new ClassNotFoundException(wanted);
                }
                if (!wanted.equals(name) && !wanted.equals(held) && !wanted.startsWith(held + "$")) {
                    return super.loadClass(wanted, resolve);
                }
                Class<?> loaded = findLoadedClass(wanted);
                return loaded != null ? loaded : define(wanted);
            }

            private Class<?> define(String wanted) throws ClassNotFoundException {
                try (InputStream in = getParent().getResourceAsStream(wanted.replace('.', '/') + ".class")) {
                    byte[] bytes = in.readAllBytes();
                    return defineClass(wanted, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(wanted, e);
                }
            }
        };
        // Initialising verifies the class, which loads each type whose place in a hierarchy the verifier must know.
        Class<?> handler = Class.forName(name, true, server);
        assertSame(server, handler.getClassLoader());
        handler.getDeclaredConstructor().newInstance();
        Class<?> tiles = Class.forName(held, true, server);
        assertSame(server, tiles.getClassLoader());
        // Reflection resolves every type a signature names, too.
        for (Class<?> nested : tiles.getDeclaredClasses()) {
            assertSame(server, Class.forName(nested.getName(), true, server).getClassLoader());
            nested.getDeclaredMethods();
        }
        tiles.getDeclaredMethods();
    }
}
