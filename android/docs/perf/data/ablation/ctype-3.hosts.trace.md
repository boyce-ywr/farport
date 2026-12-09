trace window: 5374 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     106.2     1.31     8.16
AndroidOwner:measureAndLayout                           165      65.6     0.40     7.06
animation                                                73      46.2     0.63     1.09
compose:lazy:prefetch:compose                            45      40.6     0.90     1.38
traversal                                                81      36.5     0.45     7.20
draw-VRI[MainActivity]                                   81      35.9     0.44     7.20
Record View#draw()                                       81      31.6     0.39     7.15
Compose:recompose                                        45      30.3     0.67     1.06
compose:lazy:prefetch:execute:urgent                     16      27.7     1.73     2.47
input                                                    81      23.0     0.28     0.69
VRI[MainActivity]                                        81      22.9     0.28     0.67
compose:lazy:prefetch:measure                            45      20.4     0.45     0.74
AndroidOwner:onTouch                                     96      17.8     0.19     0.61
AndroidOwner:draw                                        80      17.6     0.22     0.73

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     463.8     5.73     6.92
Drawing  0.00  0.00 #.00 #.00                            81     457.2     5.64     6.84
eglSwapBuffersWithDamageKHR                              81     424.4     5.24     6.41
egl::Surface::swapWithDamage                             81     423.9     5.23     6.40
WindowSurfaceVk::swapImpl                                81     423.6     5.23     6.40
WindowSurfaceVk::present                                 81     423.5     5.23     6.40
QueuePresentKHR                                          81     418.7     5.17     6.36
flush commands                                           81      20.6     0.25     0.35
~GraphicBuffer                                           81      15.6     0.19     0.39
freeBuffer                                               81      15.6     0.19     0.39
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.6     0.07     0.15
queueBuffer                                             162       9.3     0.06     0.18
ContextVk::flushAndSubmitCommands                       162       5.1     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       3.9     0.02     0.07
