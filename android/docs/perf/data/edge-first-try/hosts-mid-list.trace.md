trace window: 5393 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     255.8     3.16     6.96
AndroidOwner:measureAndLayout                           164     111.7     0.68     3.12
traversal                                                81      97.2     1.20     4.50
draw-VRI[MainActivity]                                   81      95.8     1.18     4.47
animation                                                74      89.5     1.21     3.05
input                                                    81      66.7     0.82     2.66
VRI[MainActivity]                                        81      66.4     0.82     2.66
compose:lazy:prefetch:compose                            44      56.4     1.28     2.74
Record View#draw()                                       81      50.7     0.63     4.04
postAndWait                                              81      43.7     0.54     3.75
compose:lazy:prefetch:execute:urgent                     16      42.4     2.65     4.12
Compose:recompose                                        45      42.2     0.94     1.85
AndroidOwner:onTouch                                     96      39.7     0.41     1.77
compose:lazy:prefetch:measure                            44      38.2     0.87     3.13

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     898.1    11.09    17.57
Drawing  0.00  0.00 #.00 #.00                            81     874.2    10.79    17.39
eglSwapBuffersWithDamageKHR                              81     738.4     9.12    15.36
egl::Surface::swapWithDamage                             81     737.5     9.10    15.34
WindowSurfaceVk::swapImpl                                81     736.9     9.10    15.34
WindowSurfaceVk::present                                 81     736.6     9.09    15.33
QueuePresentKHR                                          81     729.1     9.00    15.27
flush commands                                           81      65.0     0.80     4.97
GrDirectContextPriv::flushSurfaces                       81      64.8     0.80     4.97
GrDrawingManager::flush                                  81      64.6     0.80     4.96
~GraphicBuffer                                           81      39.6     0.49     2.66
freeBuffer                                               81      39.4     0.49     2.66
ContextVk::flushAndSubmitCommands                       162      26.2     0.16     4.38
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      23.9     0.15     0.86
