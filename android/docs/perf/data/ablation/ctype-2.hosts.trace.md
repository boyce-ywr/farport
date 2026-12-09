trace window: 5373 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     102.4     1.26     2.66
AndroidOwner:measureAndLayout                           167      61.4     0.37     1.06
animation                                                74      48.5     0.65     1.42
compose:lazy:prefetch:compose                            45      41.2     0.92     1.32
Compose:recompose                                        46      31.2     0.68     0.97
compose:lazy:prefetch:execute:urgent                     17      30.3     1.78     2.56
traversal                                                81      30.1     0.37     0.91
draw-VRI[MainActivity]                                   81      29.5     0.36     0.91
Record View#draw()                                       81      25.2     0.31     0.85
input                                                    81      23.3     0.29     0.51
VRI[MainActivity]                                        81      23.1     0.29     0.51
compose:lazy:prefetch:measure                            45      21.1     0.47     0.76
AndroidOwner:onTouch                                     96      18.6     0.19     0.66
AndroidOwner:draw                                        79      17.7     0.22     0.74

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     472.6     5.83     7.40
Drawing  0.00  0.00 #.00 #.00                            81     465.8     5.75     7.27
eglSwapBuffersWithDamageKHR                              81     431.3     5.33     6.59
egl::Surface::swapWithDamage                             81     430.9     5.32     6.58
WindowSurfaceVk::swapImpl                                81     430.6     5.32     6.58
WindowSurfaceVk::present                                 81     430.4     5.31     6.58
QueuePresentKHR                                          81     425.3     5.25     6.51
flush commands                                           81      21.6     0.27     0.42
~GraphicBuffer                                           81      16.0     0.20     0.56
freeBuffer                                               81      15.9     0.20     0.56
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.0     0.07     0.17
queueBuffer                                             162       9.5     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.4     0.03     0.11
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.2     0.03     0.08
