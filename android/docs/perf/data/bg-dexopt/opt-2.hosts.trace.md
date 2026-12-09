trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      45.0     0.56     1.17
AndroidOwner:measureAndLayout                           125      21.9     0.17     0.37
animation                                                73      16.7     0.23     0.41
traversal                                                81      16.2     0.20     0.62
draw-VRI[MainActivity]                                   81      15.6     0.19     0.61
compose:lazy:prefetch:compose                            46      11.6     0.25     0.40
input                                                    81      11.6     0.14     0.24
VRI[MainActivity]                                        81      11.4     0.14     0.24
Record View#draw()                                       81      11.3     0.14     0.55
AndroidOwner:draw                                        81      10.4     0.13     0.54
compose:lazy:prefetch:measure                            46      10.1     0.22     0.38
compose:lazy:prefetch:execute:urgent                     16       9.4     0.59     0.93
Compose:recompose                                        46       9.4     0.20     0.33
TextStringSimpleNode::measure                           104       8.8     0.08     0.26

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     487.1     6.01     6.91
Drawing  0.00  0.00 #.00 #.00                            81     480.2     5.93     6.80
eglSwapBuffersWithDamageKHR                              81     445.0     5.49     6.21
egl::Surface::swapWithDamage                             81     444.5     5.49     6.20
WindowSurfaceVk::swapImpl                                81     444.2     5.48     6.20
WindowSurfaceVk::present                                 81     444.0     5.48     6.19
QueuePresentKHR                                          81     438.9     5.42     6.13
flush commands                                           81      22.1     0.27     0.42
~GraphicBuffer                                           81      16.0     0.20     0.34
freeBuffer                                               81      15.9     0.20     0.34
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.5     0.08     0.15
queueBuffer                                             162       9.2     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.5     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.1     0.03     0.08
