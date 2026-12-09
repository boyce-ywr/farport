trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     102.6     1.27     2.51
AndroidOwner:measureAndLayout                           164      59.3     0.36     1.64
animation                                                73      47.4     0.65     1.83
compose:lazy:prefetch:compose                            44      39.6     0.90     1.20
traversal                                                81      31.2     0.39     0.99
draw-VRI[MainActivity]                                   81      30.6     0.38     0.98
Compose:recompose                                        45      30.0     0.67     0.90
Record View#draw()                                       81      26.3     0.32     0.93
compose:lazy:prefetch:execute:urgent                     14      24.7     1.76     2.40
input                                                    81      23.5     0.29     0.49
VRI[MainActivity]                                        81      23.3     0.29     0.49
compose:lazy:prefetch:measure                            44      19.9     0.45     0.72
AndroidOwner:draw                                        81      18.8     0.23     0.78
AndroidOwner:onTouch                                     96      18.2     0.19     0.64

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     475.2     5.87     6.69
Drawing  0.00  0.00 #.00 #.00                            81     468.4     5.78     6.48
eglSwapBuffersWithDamageKHR                              81     434.9     5.37     6.02
egl::Surface::swapWithDamage                             81     434.4     5.36     6.02
WindowSurfaceVk::swapImpl                                81     434.2     5.36     6.02
WindowSurfaceVk::present                                 81     433.9     5.36     6.01
QueuePresentKHR                                          81     429.4     5.30     5.96
flush commands                                           81      21.1     0.26     0.38
~GraphicBuffer                                           81      15.3     0.19     0.28
freeBuffer                                               81      15.3     0.19     0.27
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.7     0.07     0.16
queueBuffer                                             162       9.4     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       4.9     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.0     0.02     0.08
