package app.pervestiga.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PythonImportsTest {
    private val note = Files.createTempDirectory("note").toFile().apply {
        File(this, "cells").mkdirs(); File(this, "cells/train.py").writeText("x = 1\n")
        File(this, "lib").mkdirs(); File(this, "lib/__init__.py").writeText("")
        File(this, "datasets").mkdirs(); File(this, "datasets/a.csv").writeText("x\n")
    }
    private val own = { name: String -> isOwnModule(note, name) }

    @Test fun theNotesOwnFilesAreNoLibraries() {
        assertTrue(own("train") && own("lib"))
        assertFalse(own("datasets") || own("torch"))
        assertEquals(listOf("torch"), notBuiltIn("import train, numpy, torch, os", own))
        assertEquals(listOf("train", "torch"), notBuiltIn("import train, numpy, torch, os"))
    }

    @Test fun aCellRunsWhereWhatItUsesIs() {
        fun home(code: String, linux: Boolean = true, used: Boolean = true) = pythonHome(code, linux, used, own)
        // The built-in Python takes what it can, the note's own files included.
        assertEquals(PythonHome.BuiltIn, home("import numpy as np, train\nprint(train.x)"))
        // The rest is looked for in the terminal's, once something may be installed there.
        assertEquals(PythonHome.Linux, home("import einops"))
        assertEquals(PythonHome.Server, home("import torch", used = false))
        assertEquals(PythonHome.Server, home("import torch", linux = false))
        // A command runs as in the terminal, which it may be the first to use.
        assertEquals(PythonHome.Linux, home("!pip install einops\nimport einops", used = false))
        assertEquals(PythonHome.Linux, home("%%bash\nls", used = false))
        assertEquals(PythonHome.Server, home("!nvidia-smi", linux = false))
        // The note's files aren't on the server.
        assertEquals(PythonHome.BuiltIn, home("import train, torch", linux = false))
        assertEquals(PythonHome.BuiltIn, home("import train, torch", used = false))
    }

    @Test fun whatTheBuiltInPythonHasIsInstalledByItsOwnName() {
        assertEquals(mapOf("pandas" to "pandas", "sklearn" to "scikit-learn", "PIL" to "pillow"), builtInPackages("import pandas as pd, os, einops\nfrom sklearn.svm import SVC\nfrom PIL import Image"))
    }
}
