trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     103.2     1.27     2.61
AndroidOwner:measureAndLayout                           165      58.8     0.36     0.77
animation                                                73      47.7     0.65     1.86
compose:lazy:prefetch:compose                            45      41.0     0.91     1.36
traversal                                                81      31.2     0.38     0.98
draw-VRI[MainActivity]                                   81      30.5     0.38     0.97
Compose:recompose                                        45      30.5     0.68     1.05
compose:lazy:prefetch:execute:urgent                     15      26.7     1.78     2.37
Record View#draw()                                       81      26.2     0.32     0.92
input                                                    81      23.9     0.29     0.52
VRI[MainActivity]                                        81      23.7     0.29     0.52
compose:lazy:prefetch:measure                            45      20.8     0.46     0.75
AndroidOwner:draw                                        81      19.0     0.23     0.77
AndroidOwner:onTouch                                     96      18.5     0.19     0.63

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     479.4     5.92    13.46
Drawing  0.00  0.00 #.00 #.00                            81     472.7     5.84    13.36
eglSwapBuffersWithDamageKHR                              81     432.0     5.33     6.12
egl::Surface::swapWithDamage                             81     431.5     5.33     6.11
WindowSurfaceVk::swapImpl                                81     431.2     5.32     6.10
WindowSurfaceVk::present                                 81     431.0     5.32     6.10
QueuePresentKHR                                          81     426.4     5.26     6.05
flush commands                                           81      21.4     0.26     0.39
~GraphicBuffer                                           81      15.6     0.19     0.30
freeBuffer                                               81      15.5     0.19     0.30
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.9     0.07     0.13
queueBuffer                                             162       9.6     0.06     0.16
reportMetricsWithPresentTime                             81       7.6     0.09     6.86
ContextVk::flushAndSubmitCommands                       162       4.9     0.03     0.10
