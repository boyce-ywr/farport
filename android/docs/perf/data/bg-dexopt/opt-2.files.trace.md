trace window: 5385 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      52.5     0.65     8.27
AndroidOwner:measureAndLayout                           174      30.6     0.18     7.85
animation                                                75      23.4     0.31     7.93
compose:lazy:prefetch:execute:urgent                     41      19.1     0.47     0.67
traversal                                                81      16.5     0.20     0.66
draw-VRI[MainActivity]                                   81      15.9     0.20     0.65
input                                                    81      12.2     0.15     0.23
VRI[MainActivity]                                        81      12.0     0.15     0.23
compose:lazy:prefetch:measure                            57      11.9     0.21     0.34
Record View#draw()                                       81      11.2     0.14     0.59
TextStringSimpleNode::measure                           112      11.1     0.10     0.23
compose:lazy:prefetch:compose                            57      10.2     0.18     0.25
AndroidOwner:draw                                        81       9.9     0.12     0.57
Compose:recompose                                        96       8.4     0.09     0.20

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     578.2     7.14     8.86
Drawing  0.00  0.00 #.00 #.00                            81     571.1     7.05     8.75
eglSwapBuffersWithDamageKHR                              81     533.8     6.59     8.18
egl::Surface::swapWithDamage                             81     533.3     6.58     8.18
WindowSurfaceVk::swapImpl                                81     533.0     6.58     8.17
WindowSurfaceVk::present                                 81     532.8     6.58     8.17
QueuePresentKHR                                          81     527.7     6.51     8.09
flush commands                                           81      20.9     0.26     0.39
~GraphicBuffer                                           81      15.6     0.19     0.46
freeBuffer                                               81      15.5     0.19     0.46
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.5     0.07     0.15
queueBuffer                                             162       9.1     0.06     0.17
ContextVk::flushAndSubmitCommands                       162       5.5     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.4     0.03     0.09
