trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      47.6     0.59     1.29
AndroidOwner:measureAndLayout                           125      21.9     0.18     0.32
animation                                                73      16.7     0.23     0.39
traversal                                                81      16.6     0.21     0.70
draw-VRI[MainActivity]                                   81      16.0     0.20     0.69
input                                                    81      13.8     0.17     0.24
VRI[MainActivity]                                        81      13.6     0.17     0.23
Record View#draw()                                       81      11.7     0.14     0.60
compose:lazy:prefetch:compose                            46      11.5     0.25     0.39
AndroidOwner:draw                                        81      10.7     0.13     0.58
compose:lazy:prefetch:measure                            46       9.9     0.22     0.32
Compose:recompose                                        46       9.3     0.20     0.32
compose:lazy:prefetch:execute:urgent                     16       8.9     0.56     0.72
TextStringSimpleNode::measure                           104       8.7     0.08     0.23

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     476.7     5.89     9.93
Drawing  0.00  0.00 #.00 #.00                            81     470.1     5.80     9.85
eglSwapBuffersWithDamageKHR                              81     431.8     5.33     6.83
egl::Surface::swapWithDamage                             81     431.2     5.32     6.82
WindowSurfaceVk::swapImpl                                81     431.0     5.32     6.81
WindowSurfaceVk::present                                 81     430.8     5.32     6.81
QueuePresentKHR                                          81     425.4     5.25     6.72
flush commands                                           81      21.6     0.27     0.49
~GraphicBuffer                                           81      15.1     0.19     0.49
freeBuffer                                               81      15.0     0.19     0.49
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.2     0.08     0.16
queueBuffer                                             162       9.2     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       5.7     0.04     0.10
reportMetricsWithPresentTime                             81       4.8     0.06     4.10
