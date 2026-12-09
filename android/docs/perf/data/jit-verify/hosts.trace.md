trace window: 5366 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     194.8     2.41     9.85
AndroidOwner:measureAndLayout                           164      92.3     0.56     1.77
animation                                                74      75.9     1.03     1.77
traversal                                                81      61.0     0.75     3.29
draw-VRI[MainActivity]                                   81      59.7     0.74     3.27
input                                                    81      57.0     0.70     7.76
VRI[MainActivity]                                        81      56.7     0.70     7.76
compose:lazy:prefetch:compose                            45      53.7     1.19     2.44
compose:lazy:prefetch:execute:urgent                     20      47.4     2.37     4.10
Record View#draw()                                       81      41.6     0.51     2.30
Compose:recompose                                        45      39.6     0.88     1.24
AndroidOwner:onTouch                                     96      33.1     0.35     0.78
compose:lazy:prefetch:measure                            45      28.2     0.63     1.01
AndroidOwner:draw                                        79      27.1     0.34     0.99

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     676.7     8.35    14.71
Drawing  0.00  0.00 #.00 #.00                            81     662.7     8.18    14.54
eglSwapBuffersWithDamageKHR                              81     597.6     7.38    11.89
egl::Surface::swapWithDamage                             81     596.8     7.37    11.88
WindowSurfaceVk::swapImpl                                81     596.3     7.36    11.87
WindowSurfaceVk::present                                 81     596.0     7.36    11.87
QueuePresentKHR                                          81     590.6     7.29    11.75
flush commands                                           81      37.1     0.46     0.85
~GraphicBuffer                                           81      31.0     0.38     0.51
freeBuffer                                               81      30.9     0.38     0.51
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      19.9     0.12     0.25
queueBuffer                                             162      15.9     0.10     0.21
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       7.0     0.04     0.13
ContextVk::flushAndSubmitCommands                       162       6.5     0.04     0.37
