// SPDX-License-Identifier: MIT
// Copyright (c) 2026 BaiCaiYu
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import net.minecraft.client.gui.screens.Screen;

import java.util.function.Consumer;

/** The host owns blueprint storage and presentation. */
public final class EditorBlueprints {
    @FunctionalInterface
    public interface Factory {
        Screen create(PolyScreen editor, PolyShape draft, Consumer<PolyShape> accept);
    }

    private static Factory factory;

    public static void bind(Factory value) { factory = value; }
    static boolean available() { return factory != null; }
    static Screen create(PolyScreen editor, PolyShape draft, Consumer<PolyShape> accept) {
        return factory.create(editor,draft,accept);
    }

    private EditorBlueprints() {}
}
