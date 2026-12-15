# Stylus input validation

The source changes implement a shared pointer-classification and sample-capture layer for the PDF viewport and workspace. A real stylus-equipped Android device is required to validate OEM driver behavior; this environment has no connected physical device, so hardware validation has not been claimed.

## Test matrix on the target device

1. Select Pen. Draw slow curves, fast diagonals, tight loops, dots, and strokes at light/heavy pressure on a PDF and on the workspace. Confirm strokes render continuously and pressure changes are retained.
2. Keep Pen selected and drag with one finger over blank PDF space and over the workspace. Confirm the PDF scrolls and the workspace pans; confirm no ink is created. Pinch with two fingers and confirm zoom works.
3. Draw with the stylus while briefly resting a finger/palm on the display. Confirm the in-progress stroke is cancelled rather than committed as a spurious line. Confirm a second pointer never starts another stroke.
4. Select Highlighter and repeat the drawing and finger-navigation tests.
5. If the pen has a physical eraser end, draw with Pen selected and flip the pen to its eraser end. Confirm existing annotations erase continuously on both surfaces. If Android reports the eraser as a button rather than `TOOL_TYPE_ERASER`, this path may not activate and requires device-specific handling.
6. Interrupt a stroke with app backgrounding, incoming UI, or a pointer cancellation. Confirm no partial stroke is persisted and subsequent input works normally.
7. Undo and redo several drawn and erased operations; close and reopen the project and confirm completed strokes persist.

Record device model, Android version, stylus model, and whether pressure/eraser behavior passed. Test at least one supported device before shipping.
