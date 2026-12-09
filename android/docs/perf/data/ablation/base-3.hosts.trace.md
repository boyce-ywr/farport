trace window: 5382 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     102.3     1.26     2.73
AndroidOwner:measureAndLayout                           165      60.2     0.36     1.14
animation                                                73      47.7     0.65     1.52
compose:lazy:prefetch:compose                            45      39.9     0.89     1.42
traversal                                                81      30.4     0.38     1.06
Compose:recompose                                        46      30.2     0.66     1.09
draw-VRI[MainActivity]                                   81      29.8     0.37     1.05
compose:lazy:prefetch:execute:urgent                     16      26.8     1.67     2.33
Record View#draw()                                       81      25.4     0.31     0.98
input                                                    81      23.7     0.29     0.55
VRI[MainActivity]                                        81      23.5     0.29     0.55
compose:lazy:prefetch:measure                            45      20.5     0.46     0.75
AndroidOwner:onTouch                                     96      18.4     0.19     0.67
AndroidOwner:draw                                        80      17.8     0.22     0.83

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     474.5     5.86     6.81
Drawing  0.00  0.00 #.00 #.00                            81     467.7     5.77     6.70
eglSwapBuffersWithDamageKHR                              81     435.0     5.37     6.20
egl::Surface::swapWithDamage                             81     434.5     5.36     6.19
WindowSurfaceVk::swapImpl                                81     434.2     5.36     6.19
WindowSurfaceVk::present                                 81     434.0     5.36     6.19
QueuePresentKHR                                          81     429.6     5.30     6.13
flush commands                                           81      20.2     0.25     0.36
~GraphicBuffer                                           81      15.3     0.19     0.35
freeBuffer                                               81      15.2     0.19     0.35
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.0     0.07     0.13
queueBuffer                                             162       9.0     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       4.7     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       3.9     0.02     0.07
