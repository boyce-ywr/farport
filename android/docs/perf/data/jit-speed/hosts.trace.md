trace window: 5379 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      79.5     0.98     2.93
traversal                                                81      36.4     0.45     2.01
draw-VRI[MainActivity]                                   81      35.3     0.44     1.98
AndroidOwner:measureAndLayout                           166      31.9     0.19     0.51
animation                                                74      23.4     0.32     0.51
Record View#draw()                                       81      19.0     0.23     0.96
input                                                    81      19.0     0.23     0.43
VRI[MainActivity]                                        81      18.7     0.23     0.42
compose:lazy:prefetch:compose                            45      16.3     0.36     2.04
compose:lazy:prefetch:execute:urgent                     18      15.4     0.86     2.81
postAndWait                                              81      15.1     0.19     1.87
AndroidOwner:draw                                        80      14.7     0.18     0.85
compose:lazy:prefetch:measure                            45      13.7     0.30     0.52
Compose:recompose                                        45      13.4     0.30     1.96

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     646.2     7.98    25.93
Drawing  0.00  0.00 #.00 #.00                            81     635.1     7.84    25.80
eglSwapBuffersWithDamageKHR                              81     570.6     7.05    25.25
egl::Surface::swapWithDamage                             81     570.0     7.04    25.24
WindowSurfaceVk::swapImpl                                81     569.5     7.03    25.24
WindowSurfaceVk::present                                 81     569.3     7.03    25.23
QueuePresentKHR                                          81     562.8     6.95    25.19
flush commands                                           81      33.3     0.41     0.78
~GraphicBuffer                                           81      24.6     0.30     0.47
freeBuffer                                               81      24.5     0.30     0.47
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      18.0     0.11     0.29
queueBuffer                                             162      14.0     0.09     0.17
reportMetricsWithPresentTime                             81      11.4     0.14     6.48
ContextVk::flushAndSubmitCommands                       162       7.4     0.05     1.05
