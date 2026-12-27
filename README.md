# Pathologist-in-the-Loop Cell QC for QuPath

**Helps pathologists quickly check and annotate nuclei, so the corrected labels can be used to train better models.**

Works with [QuPath](https://qupath.github.io), ten cells at a time.

![The review page: cells with tissue context, the current label, confidence and suggestions](docs/review-page.jpg)

## Purpose

Training a good cell classifier needs many nuclei labeled by experts, and that takes a lot of a pathologist's time. A model can label thousands of nuclei in seconds, but some of those labels are wrong. This project closes the gap:

1. **A model labels the nuclei**, for example HistoPLUS or HoVer-Net.
2. **A pathologist checks them quickly.** The *Cell Review* page shows each nucleus with its surrounding tissue, least certain first. One key confirms or corrects it.
3. **The checked labels become training data.** One command exports them as GeoJSON, a table and image patches.

QuPath is excellent for viewing large images, but finding, judging and relabeling nuclei one by one is slow. This tool brings the nuclei to the expert and sends every decision straight back to QuPath.

## What it does

- **Shows each cell in context.** Every picture has the cell outlined, its neighbors, the current label and the model's confidence.
- **Suggests alternatives.** Other classes are ranked by probability when the model provides them.
- **Jumps to the exact cell.** *See in QuPath* selects the cell, centers it and zooms in. It also works the other way: select a cell in QuPath and load it in the page.
- **Works with any model.** Labels come from QuPath or from a GeoJSON file. Nothing is tied to one classifier.
- **Supports fair evaluation.** Experts can review a random sample with the model's label hidden.
- **Exports training data.** Only labels an expert confirmed or corrected are included.
- **Keeps a record.** Each decision goes to a CSV log with the reviewer, the time, the model label and the final label. Undo is always available.
- **Follows QuPath's display.** Channel, color and contrast changes in QuPath also change the pictures, for H&E and multiplexed images.

![After "See in QuPath", the chosen cell is selected in yellow and centered](docs/qupath-zoom.jpg)

## Try it with the example

You need [QuPath](https://qupath.github.io) 0.7 and a web browser. There is nothing else to install.

1. Download this repository (**Code > Download ZIP**) and unzip it.
2. Drag `example/tcga_hnsc_crop.ome.tif` onto the QuPath window. If QuPath asks for the image type, choose **Brightfield H&E**.
3. Drag `cell_review.groovy` onto the QuPath window. It opens in the script editor.
4. Choose **Run > Run**. The cells load and the review page opens in your browser.

> **No image, or no cells?** Open the image and the cell file separately. See [If the image or cells do not appear](docs/USER_GUIDE.md#if-the-image-or-cells-do-not-appear).

The example is a 1 × 1 mm region of a **public** oral tongue cancer slide from TCGA, with 8,223 nuclei labeled by HistoPLUS. No pathologist has checked these labels. The decisions in the screenshots only show how the tool works and are not expert annotations. See [the example's sources and terms](example/README.md).

It comes from my companion project, [Foundation Models for Cell and Tissue Analysis](https://github.com/naqibUVa/Foundation-Models-for-Cell-and-Tissue-Analysis-in-H-E-and-Multiplex-Whole-Slide-Images-and-TMA-Cores), which compares five ways to find and label nuclei on this same region. That project makes the labels. This one lets an expert check them.

## Turn reviewed cells into training data

```bash
python tools/make_training_set.py cell_review_log.csv example/tcga_hnsc_crop_cells.geojson training --image example/tcga_hnsc_crop.ome.tif
```

The log is in your QuPath project folder, or in your home folder if you did not use a project. The command writes:

| Output | Contents |
|---|---|
| `training/reviewed_cells.geojson` | Outlines with the expert's label, ready for QuPath or segmentation models |
| `training/labels.csv` | One row per nucleus: position, expert label, model label and confidence |
| `training/patches/<class>/` | One 64 × 64 pixel picture per nucleus, sorted by class |

Cells marked unsure or undone are left out. Without `--image`, no pictures are made and plain Python is enough. With it, install `numpy pillow tifffile imagecodecs`.

## Use your own data

Put a GeoJSON file next to the image, with the same name:

```
slide_01.ome.tif
slide_01_cells.geojson
```

Each cell needs a class. Confidence and the other probabilities are optional:

```json
{
  "type": "Feature",
  "geometry": {"type": "Polygon", "coordinates": [[[134, 175], [150, 182], [140, 209], [134, 175]]]},
  "properties": {
    "objectType": "detection",
    "classification": {"name": "Cancer cell", "color": [220, 40, 40]},
    "measurements": {
      "Confidence": 0.60,
      "P: Cancer cell": 0.60,
      "P: Fibroblasts": 0.25,
      "P: Lymphocytes": 0.15
    }
  }
}
```

Coordinates are in full-resolution image pixels. Cells that were detected and classified in QuPath work without any file. File endings and measurement names can be changed at the top of the script.

The [user guide](docs/USER_GUIDE.md) covers keyboard shortcuts, saving, the log and troubleshooting.

## How it works

```mermaid
flowchart TB
    G["Image + cell GeoJSON"] --> Q
    subgraph Q["QuPath"]
        V["Viewer and cell objects"] <--> S["cell_review.groovy<br/>small local web server"]
    end
    S -- "cell pictures, labels, state" --> B["Review page<br/>in the browser"]
    B -- "label, undo, go to cell, save" --> S
    S --> L["CSV review log"]
    L --> T["Training set<br/>GeoJSON, table, patches"]
```

The script runs inside QuPath and serves one web page to the same computer. The page sends short commands, and the script applies them to QuPath's viewer and objects.

Some design choices:

- **One file, no dependencies.** QuPath's bundled Java has no built-in HTTP server module, so the script has a minimal one built on sockets.
- **Local only.** The server listens on `127.0.0.1`. Every request needs a random key that changes on each run, and requests with another host name are refused.
- **Safe updates.** Changes run on QuPath's interface thread. A command meant for an image that is no longer open is refused.
- **Reversible.** The model's label and confidence are kept with each reviewed cell, and the original GeoJSON is never changed.

| File | Purpose |
|---|---|
| `cell_review.groovy` | The tool. This is the only file you need. |
| `src/` | The script and the web page as separate files, for editing |
| `build.py` | Combines `src/` into `cell_review.groovy` |
| `tools/make_training_set.py` | Turns the review log into training data |
| `example/` | Public TCGA image, its cells, their sources and the script that makes the image |
| `docs/` | User guide and screenshots |

## Tested

The current version was tested in QuPath 0.7.0 on Linux with the example: loading, relabeling, undo, zooming, the log and the training export. An earlier version was also tested in 0.6.0 and 0.7.1, on a four-channel image. With 500,000 cells, building the review list took about 3 to 6 seconds.

## Limits

- Reviewing only uncertain cells gives a training set with unusual class balance. Mix in a random sample.
- The default order shows the least certain cells first. Its error rate is **not** the model's error rate. Use *Random sample* with *Hide model label* to estimate accuracy.
- One reviewer at a time, on the computer that runs QuPath.
- It corrects labels, not cell outlines. It prepares training data but does not train a model.
- For research use only, not for diagnosis.

## Related tools

Human review of cell labels is an established idea. [SP Classify](https://github.com/mikemcka/qupath-extension-sp-classify) trains classifiers inside QuPath and reviews the cells where they disagree. [PatchSorter](https://doi.org/10.1038/s41746-024-01150-4) and [nuclei.io](https://github.com/huangzhii/nuclei.io) speed up labeling with models that learn from the user. This is a smaller tool with a different aim: checking labels from any existing model without leaving QuPath.

## Author

**Naqib Sad Pathan**, PhD candidate in Electrical and Computer Engineering, University of Virginia. Developed with AI assistance (Claude).

This is an independent project and not an official part of QuPath. If you use it in research, please [cite QuPath](https://qupath.readthedocs.io/en/stable/docs/intro/citing.html).

## License

[GNU General Public License v3.0](LICENSE), the same license as QuPath. The example data has its own terms: see [example/README.md](example/README.md).
