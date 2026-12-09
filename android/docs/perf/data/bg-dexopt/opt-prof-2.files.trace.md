trace window: 5374 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      45.1     0.56     1.11
AndroidOwner:measureAndLayout                           173      21.4     0.12     0.31
compose:lazy:prefetch:execute:urgent                     40      17.0     0.42     0.66
traversal                                                81      16.3     0.20     0.67
draw-VRI[MainActivity]                                   81      15.7     0.19     0.66
animation                                                75      14.9     0.20     0.42
input                                                    81      13.5     0.17     0.30
VRI[MainActivity]                                        81      13.4     0.17     0.30
Record View#draw()                                       81      11.0     0.14     0.60
compose:lazy:prefetch:measure                            57      10.9     0.19     0.31
TextStringSimpleNode::measure                           112      10.1     0.09     0.24
AndroidOwner:draw                                        81       9.6     0.12     0.58
compose:lazy:prefetch:compose                            57       8.8     0.15     0.25
AndroidOwner:onTouch                                     96       7.8     0.08     0.28

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     567.2     7.00     8.60
Drawing  0.00  0.00 #.00 #.00                            81     560.2     6.92     8.38
eglSwapBuffersWithDamageKHR                              81     523.3     6.46     7.62
egl::Surface::swapWithDamage                             81     522.8     6.45     7.61
WindowSurfaceVk::swapImpl                                81     522.5     6.45     7.60
WindowSurfaceVk::present                                 81     522.3     6.45     7.60
QueuePresentKHR                                          81     517.4     6.39     7.52
flush commands                                           81      20.7     0.26     0.37
~GraphicBuffer                                           81      14.5     0.18     0.28
freeBuffer                                               81      14.4     0.18     0.28
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.3     0.07     0.13
queueBuffer                                             162       9.0     0.06     0.17
ContextVk::flushAndSubmitCommands                       162       5.2     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.4     0.03     0.09
