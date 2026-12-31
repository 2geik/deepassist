"""Turns the exported ONNX stages into ONNX Runtime's own format with the graph optimizations already done.

The app loads the model at the start of every session, and optimizing 1,600 nodes on the phone took most of that
time. Use the ONNX Runtime version of app/build.gradle.kts, and "extended" optimizations: the level above depends
on the processor.

    python optimize.py out/ ../../app/src/main/assets/ema/
"""
import sys
from pathlib import Path

import onnxruntime as ort

source, target = map(Path, sys.argv[1:3])
for stage in ("text", "sound", "decoder"):
    options = ort.SessionOptions()
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED
    options.optimized_model_filepath = str(target / f"{stage}.ort")
    options.add_session_config_entry("session.save_model_format", "ORT")
    ort.InferenceSession(str(source / f"{stage}.onnx"), options, providers=["CPUExecutionProvider"])
