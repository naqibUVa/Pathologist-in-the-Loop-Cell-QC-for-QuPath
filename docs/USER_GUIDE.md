# User guide: Pathologist-in-the-Loop Cell QC for QuPath

## Start

1. Open an image in QuPath, on its own or from a project.
2. Drag `cell_review.groovy` onto the QuPath window, then choose **Run > Run** in the script editor.
3. Put the browser and QuPath side by side, and type your initials in **Reviewer**.

To keep the tool in a QuPath menu, copy the script into a folder named `scripts` inside your QuPath project. It then appears under **Automate > Project scripts**.

## If the image or cells do not appear

**The project opens but the viewer is empty.** This is normal. QuPath does not open an image by itself. Double-click the image name in the **Project** tab on the left. Press **Shift+A** if the left panel is hidden.

**The image still does not show, or the list is empty.** Open the image and its cells separately:

1. **Image.** Drag the image file (such as `slide_01.ome.tif`) onto the QuPath window, or use **File > Open**. If QuPath asks for the image type, choose **Brightfield H&E** for H&E.
2. **Script.** Run `cell_review.groovy`. If the cell file is next to the image and named `slide_01_cells.geojson`, the cells load now, and you can skip step 3.
3. **Cells.** If there are still no cells, drag the cell GeoJSON onto the open image and confirm the import. The review page fills in within a few seconds.
4. **Region outline (optional).** Drag any region annotation GeoJSON the same way.

Things to know when you open files separately:

- **Open the image first.** A GeoJSON file dropped on an empty QuPath window opens as text.
- **Do not import the same cells twice.** If outlines already show, the cells are loaded.
- **Hand-imported cells may show a name tag on each cell.** Turn them off with **View > Show annotation names**. The review works the same.
- **Hand-imported cells need a confidence value** if the file calls them annotations. Without one, the tool cannot tell them from ordinary regions.
- **`source_id` stays empty in the log** for hand-imported cells. Match them by position (`x_px`, `y_px`) instead.
- **There is no project to save to.** Use **File > Save** in QuPath. The log goes to your home folder.

**The image will not open at all.** Check that its drive is connected, and look for red lines in **View > Show log**.

## Review

The white outline is the cell to judge. Thin colored outlines are its neighbors.

| To do this | Click | Key |
|---|---|---|
| Confirm the model label | The first label | `1` |
| Correct it | Another label, or **Other label…** for the full list or a new class | `2` to `5` |
| Zoom QuPath to the cell | **See in QuPath** | `G` |
| Mark as unsure | **Unsure** | `S` |
| Undo | **Undo** | `U` |
| Move between cells | A picture | `←` `→` |
| Next page | **Next 10** | `N` |
| Load a cell from QuPath | Select it there, then **Load cell selected in QuPath** | |

## Save

**Save to project** stores the labels in the QuPath project. Without a project, use **File > Save** in QuPath.

Each decision is also added at once to `cell_review_log.csv`, in the project folder or in your home folder if there is no project. Its columns are time, reviewer, image, cell ID, source ID, position, model label, model confidence, final label and action.

## Export training data

`tools/make_training_set.py` turns the log into a training set. The [README](../README.md#turn-reviewed-cells-into-training-data) shows the command.

- If the log covers several images, choose one with `--name "image name"`.
- If a cell was reviewed more than once, the last decision counts.
- The script matches cells by `source_id`, so let the tool load the cell file itself (step 2 above) instead of dragging it in by hand.

## Other problems

| What you see | What to do |
|---|---|
| "No connection to QuPath" | QuPath was closed. Open it, run the script again and use the new page. |
| "This page is from an earlier run" | Close this tab and use the page from the latest run. |
| No browser page opens | Copy the `http://127.0.0.1:...` address from the bottom of the script window. |
| Pictures look too close or too far | The image may have no pixel size. Set it in QuPath's **Image** tab, or use the **View** slider. |
