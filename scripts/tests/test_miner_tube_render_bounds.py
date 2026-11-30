#!/usr/bin/env python3
"""Pump and Mining Well tubes must stay visible while the machine block is off screen.

NeoForge culls a block entity renderer against getRenderBoundingBox(T); the default is the one-block box of the
machine, so a renderer that draws a tube down to the target has to forward the tile's box (which reaches the tube end).
"""
from __future__ import annotations

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RENDER = ROOT / 'source-families/1.21.X/src/main/java/buildcraft/factory/client/render'
MINER = ROOT / 'source-platforms/neoforge/src/main/java/buildcraft/factory/tile/TileMiner.java'


class MinerTubeRenderBounds(unittest.TestCase):
    def test_tube_renderers_forward_the_tile_render_box(self):
        for name, tile in (('RenderPump', 'TilePump'), ('RenderMiningWell', 'TileMiningWell')):
            with self.subTest(renderer=name):
                text = (RENDER / f'{name}.java').read_text(encoding='utf-8')
                self.assertRegex(
                    text,
                    r'public\s+AABB\s+getRenderBoundingBox\(\s*' + tile + r'\s+\w+\s*\)\s*\{\s*return\s+\w+\.getRenderBoundingBox\(\);',
                    f'{name} culls the tube against the one-block default box',
                )

    def test_tile_render_box_reaches_the_tube_end(self):
        text = MINER.read_text(encoding='utf-8')
        body = re.search(r'public AABB getRenderBoundingBox\(\)\s*\{(.*?)\}', text, re.S).group(1)
        # RenderTube ends the tube at pos.y - length: the box must extend the full length below the block, not length - 1.
        self.assertNotIn('1-currentLength', body.replace(' ', ''))
        self.assertIn('expandTowards(0, -', body)


if __name__ == '__main__':
    unittest.main()
