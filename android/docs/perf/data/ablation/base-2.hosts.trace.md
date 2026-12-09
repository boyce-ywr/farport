trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     102.0     1.26     2.50
AndroidOwner:measureAndLayout                           165      59.0     0.36     1.69
animation                                                74      46.6     0.63     1.87
compose:lazy:prefetch:compose                            44      39.2     0.89     1.22
traversal                                                81      31.5     0.39     1.04
draw-VRI[MainActivity]                                   81      30.9     0.38     1.03
Compose:recompose                                        45      29.5     0.66     0.92
Record View#draw()                                       81      25.8     0.32     0.97
compose:lazy:prefetch:execute:urgent                     14      23.9     1.71     2.14
input                                                    81      23.4     0.29     0.50
VRI[MainActivity]                                        81      23.3     0.29     0.50
compose:lazy:prefetch:measure                            44      19.7     0.45     0.71
AndroidOwner:onTouch                                     96      18.4     0.19     0.63
AndroidOwner:draw                                        81      17.9     0.22     0.81

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     483.6     5.97    10.48
Drawing  0.00  0.00 #.00 #.00                            81     476.2     5.88     9.99
eglSwapBuffersWithDamageKHR                              81     438.1     5.41     6.39
egl::Surface::swapWithDamage                             81     437.6     5.40     6.38
WindowSurfaceVk::swapImpl                                81     437.3     5.40     6.37
WindowSurfaceVk::present                                 81     437.1     5.40     6.37
QueuePresentKHR                                          81     432.8     5.34     6.29
flush commands                                           81      20.8     0.26     0.42
~GraphicBuffer                                           81      15.3     0.19     0.46
freeBuffer                                               81      15.3     0.19     0.46
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.6     0.07     0.17
queueBuffer                                             162       9.4     0.06     0.18
reportMetricsWithPresentTime                             81       5.1     0.06     4.39
ContextVk::flushAndSubmitCommands                       162       4.7     0.03     0.07
