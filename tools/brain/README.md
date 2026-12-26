# Spartan's own AI

`brain/brain-1.bin` is made here. `examples.txt` holds the sentences it learned each command from; `cases.tsv` and `held.tsv` are
only for testing it. To make a new one: put `model.safetensors` and `vocab.txt` of
[all-MiniLM-L6-v2](https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2) (Apache License 2.0) in this folder, install
numpy, scipy, safetensors and scikit-learn, and run `python export.py`. Save the result as `brain/brain-<n>.bin` under a new number and
put its size and checksum in `Brain.kt`: installed apps only accept the exact file they were tested with.
