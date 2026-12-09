trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     108.6     1.34     9.15
AndroidOwner:measureAndLayout                           124      65.1     0.53     7.62
animation                                                74      57.0     0.77     7.90
compose:lazy:prefetch:compose                            45      35.7     0.79     1.23
input                                                    81      26.8     0.33     0.92
VRI[MainActivity]                                        81      26.6     0.33     0.89
Compose:recompose                                        46      26.0     0.56     0.93
compose:lazy:prefetch:execute:urgent                     16      24.6     1.54     2.11
traversal                                                81      24.3     0.30     0.87
draw-VRI[MainActivity]                                   81      23.7     0.29     0.86
compose:lazy:prefetch:measure                            45      20.1     0.45     0.75
AndroidOwner:onTouch                                     96      20.0     0.21     0.62
Record View#draw()                                       81      19.4     0.24     0.81
AndroidOwner:draw                                        81      16.9     0.21     0.79

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     456.6     5.64     6.72
Drawing  0.00  0.00 #.00 #.00                            81     450.2     5.56     6.52
eglSwapBuffersWithDamageKHR                              81     417.7     5.16     6.00
egl::Surface::swapWithDamage                             81     417.2     5.15     6.00
WindowSurfaceVk::swapImpl                                81     416.9     5.15     5.99
WindowSurfaceVk::present                                 81     416.8     5.15     5.99
QueuePresentKHR                                          81     411.8     5.08     5.94
flush commands                                           81      20.7     0.26     0.39
~GraphicBuffer                                           81      14.1     0.17     0.27
freeBuffer                                               81      14.0     0.17     0.26
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.5     0.07     0.14
queueBuffer                                             162      10.5     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.2     0.03     0.10
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       4.1     0.05     0.11
