trace window: 5373 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     192.6     2.38     6.46
AndroidOwner:measureAndLayout                           171      80.1     0.47     2.58
traversal                                                81      72.6     0.90     3.58
animation                                                76      72.5     0.95     2.88
draw-VRI[MainActivity]                                   81      71.3     0.88     3.56
compose:lazy:prefetch:execute:urgent                     42      65.9     1.57     2.81
input                                                    81      46.6     0.58     1.93
VRI[MainActivity]                                        81      46.3     0.57     1.92
postAndWait                                              81      42.3     0.52     3.41
compose:lazy:prefetch:compose                            55      40.0     0.73     1.29
AndroidOwner:onTouch                                     96      31.4     0.33     0.91
Compose:recompose                                        94      30.2     0.32     1.07
Record View#draw()                                       81      27.9     0.34     1.26
compose:lazy:prefetch:measure                            55      27.5     0.50     1.12

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     870.8    10.75    24.14
Drawing  0.00  0.00 #.00 #.00                            81     852.2    10.52    23.99
eglSwapBuffersWithDamageKHR                              81     762.4     9.41    23.24
egl::Surface::swapWithDamage                             81     761.7     9.40    23.23
WindowSurfaceVk::swapImpl                                81     761.2     9.40    23.23
WindowSurfaceVk::present                                 81     760.9     9.39    23.23
QueuePresentKHR                                          81     754.3     9.31    23.17
flush commands                                           81      45.1     0.56     2.50
~GraphicBuffer                                           81      32.5     0.40     2.07
freeBuffer                                               81      32.4     0.40     2.07
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      21.0     0.13     1.14
reportMetricsWithPresentTime                             81      16.7     0.21     9.10
queueBuffer                                             162      15.5     0.10     0.21
ContextVk::flushAndSubmitCommands                       162      12.3     0.08     1.91
