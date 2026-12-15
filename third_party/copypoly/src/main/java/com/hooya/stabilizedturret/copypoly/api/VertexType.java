// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.api;

/** Normal vertices define the base surface; custom vertices need explicit connections. */
public enum VertexType {
    NORMAL, CUSTOM, CUT;

    public boolean editable() { return this!=CUT; }
}
